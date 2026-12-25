/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Reading a YouTube stream as a run of bounded ranges, with the total taken from the address's
 * "clen" value, follows BitChord's ChunkedDataSource (GPL-3.0, credited in NOTICE.md).
 */
package com.music.spotui.plugin.host.media

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.InterruptedIOException
import okhttp3.Call

/**
 * Reads a stream as consecutive bounded ranges of at most [rangeBytes] each, and presents them to
 * the player as one continuous read. YouTube's media servers send an open-ended request at about
 * playback speed and some of them refuse it outright, while each bounded range arrives at full
 * network speed; the player therefore asks for ranges so it can build a buffer.
 *
 * The total length comes from the address's `clen` value, which every YouTube media address
 * carries. An address without it is passed through unchanged.
 *
 * With [keepHead] the opening of a stream is read as a small range of its own and kept in
 * [StreamHeads]: a player that starts in the middle of a file reads the opening first and then
 * leaves it, which would end the connection in the middle of a large range. An opening that is
 * already kept is not requested again.
 */
@OptIn(UnstableApi::class)
class RangedReadDataSource(
    private val upstream: DataSource,
    private val rangeBytes: Long,
    private val keepHead: Boolean = false,
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var rangeRemaining = 0L
    private var rangeOpen = false
    private var passthrough = false

    /** The kept opening this read starts in, or null. */
    private var head: ByteArray? = null

    /** The opening being read from the server, to keep once it is complete. */
    private var newHead: ByteArray? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position
        val total = totalLength(dataSpec.uri)
        if (total == null) {
            passthrough = true
            rangeOpen = true
            return upstream.open(dataSpec)
        }
        passthrough = false
        val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else minOf(total, position + dataSpec.length)
        bytesRemaining = (end - position).coerceAtLeast(0L)
        head = if (keepHead && position < StreamHeads.BYTES) keptHead(dataSpec.uri.toString())?.takeIf { position < it.size } else null
        if (bytesRemaining > 0 && head == null) openRange()
        return bytesRemaining
    }

    /** The kept opening of [address]; the player interrupts its loading thread to stop a load. */
    private fun keptHead(address: String): ByteArray? = try {
        StreamHeads.await(address)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    }

    private fun openRange() {
        val opening = keepHead && position == 0L && head == null
        val length = minOf(if (opening) minOf(rangeBytes, StreamHeads.BYTES.toLong()) else rangeBytes, bytesRemaining)
        newHead = if (opening) ByteArray(length.toInt()) else null
        val spec = requireNotNull(baseSpec).buildUpon().setPosition(position).setLength(length).build()
        try {
            upstream.open(spec)
        } catch (e: Exception) {
            if (e !is InterruptedIOException && e.cause !is InterruptedIOException) {
                val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                Log.w(TAG, "range $position-${position + length - 1} refused for client " +
                    "${spec.uri.getQueryParameter("c")} (${code ?: e.javaClass.simpleName})")
                if (code in REFUSALS) synchronized(refused) { refused[spec.uri.toString()] = Unit }
            }
            throw e
        }
        rangeRemaining = length
        rangeOpen = true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        head?.let { kept ->
            if (position < kept.size) {
                val count = minOf(length.toLong(), kept.size - position, bytesRemaining).toInt()
                System.arraycopy(kept, position.toInt(), buffer, offset, count)
                position += count
                bytesRemaining -= count
                return count
            }
        }
        // A range that ends early is opened again for the part that did not arrive; this is also
        // how the read moves on to the next range. The attempt limit stops a server that sends
        // nothing from holding the loader.
        repeat(MAX_EMPTY_RANGES) {
            if (rangeRemaining == 0L) {
                closeRange()
                openRange()
            }
            val read = upstream.read(buffer, offset, minOf(length.toLong(), rangeRemaining).toInt())
            if (read != C.RESULT_END_OF_INPUT) {
                newHead?.let { opening ->
                    System.arraycopy(buffer, offset, opening, position.toInt(), read)
                    if (position + read >= opening.size) {
                        StreamHeads.keep(requireNotNull(baseSpec).uri.toString(), opening)
                        newHead = null
                    }
                }
                position += read
                rangeRemaining -= read
                bytesRemaining -= read
                return read
            }
            rangeRemaining = 0L
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun closeRange() {
        if (rangeOpen) {
            upstream.close()
            rangeOpen = false
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeRange()
        baseSpec = null
        head = null
        newHead = null
        bytesRemaining = 0L
        rangeRemaining = 0L
    }

    /** Creates ranged sources over [upstream]; see [RangedReadDataSource] for [keepHead]. */
    class Factory(
        private val upstream: DataSource.Factory,
        private val rangeBytes: Long,
        private val keepHead: Boolean = false,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = RangedReadDataSource(upstream.createDataSource(), rangeBytes, keepHead)
    }

    companion object {
        private const val TAG = "SpotishitYouTube"

        /** Enough to recover from a short range, not enough to wait on a server that sends nothing. */
        private const val MAX_EMPTY_RANGES = 3

        /** Answers after which an address is of no more use: it is too old, or was issued on another network. */
        private val REFUSALS = setOf(401, 403, 404, 410)

        private const val MAX_REFUSED = 32
        private val refused = object : LinkedHashMap<String, Unit>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > MAX_REFUSED
        }

        /** Whether the server refused to go on with the stream at [address], so it is not handed out again. */
        fun wasRefused(address: String): Boolean = synchronized(refused) { address in refused }

        /** The stream's total length from its `clen` value, or null when the address has none. */
        internal fun totalLength(uri: Uri): Long? =
            runCatching { uri.getQueryParameter("clen")?.toLongOrNull() }.getOrNull()?.takeIf { it > 0 }

        /**
         * A source factory for a YouTube stream: HTTP requests carry [headers] (the user agent of
         * the client that issued the address, and web origin headers where that client needs
         * them), and reads are split into ranges of [rangeBytes]. The requests go through [calls],
         * so every reader of one media server shares its connections.
         */
        fun youTubeFactory(headers: Map<String, String>, rangeBytes: Long, calls: Call.Factory): DataSource.Factory =
            Factory(PooledHttpDataSource.Factory(calls, headers), rangeBytes, keepHead = true)
    }
}
