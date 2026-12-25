/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.lossless

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Keeps a copy of the opening of a lossless stream that reaches the player through a pipe and is
 * not stored in the playback cache, so that [LosslessCheck] can read it.
 *
 * An extension that sends its audio through a pipe without naming a stable cache key (for
 * example ALAC assembled from HLS fragments) leaves no bytes on the phone that the check could
 * read, so such songs were never checked. [wrap] puts a pass-through data source in front of the
 * pipe: every byte the player reads is passed on unchanged, and the first [LIMIT_BYTES] are also
 * written to a file in the app's cache folder. Nothing is requested from the network for this.
 *
 * Each such stream is also registered under its stable result key (the source, quality and
 * track, without the pipe's one-time address), so a stored result is found when the song plays
 * again, and no copy is made then. At most [KEEP] copies exist at a time (the playing song, a
 * prepared next song and the song before); the oldest is deleted when another one starts, and
 * [release] deletes a copy once its check has a result. File work happens on the player's loading
 * thread or the check's worker thread, never on the main thread.
 */
@OptIn(UnstableApi::class)
object LosslessTap {
    /** Bytes kept per stream: about 45 s of 24-bit, 96 kHz ALAC, more at lower rates. */
    const val LIMIT_BYTES = 24L * 1024 * 1024

    private const val KEEP = 3
    private const val KEYS = 16
    private const val FOLDER = "lossless-tap"

    /** The kept opening of one stream. [key] is the key its check result is stored under. */
    class Tap internal constructor(val uri: String, val key: String, internal val file: File) {
        /** Bytes copied so far, all from the start of the stream. */
        @Volatile var bytes: Long = 0L
            internal set

        /** True once the stream ended or [LIMIT_BYTES] were copied: no more bytes will come. */
        @Volatile var ended: Boolean = false
            internal set

        @Volatile internal var released: Boolean = false
    }

    private val taps = LinkedHashMap<String, Tap>()
    private val keys = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > KEYS
    }
    @Volatile private var swept = false

    /**
     * True when the stream described by [mimeType], [codec] and [container] is FLAC or ALAC, the
     * formats the check can read.
     */
    fun wanted(mimeType: String?, codec: String?, container: String?): Boolean {
        val m = mimeType.orEmpty().lowercase(Locale.ROOT)
        val c = codec.orEmpty().lowercase(Locale.ROOT)
        val k = container.orEmpty().lowercase(Locale.ROOT)
        return c == "alac" || c == "flac" || m == "audio/flac" || m == "audio/x-flac" || m == "audio/alac" || k == "flac"
    }

    /**
     * Registers the stream played as [uri] under the result key [key] and returns a factory whose
     * sources pass [upstream]'s bytes through and keep the opening of the stream. Returns
     * [upstream] unchanged when [uri] is null, a result for [key] is already stored, or a battery
     * saving mode is on (the check does not decode new files then).
     */
    fun wrap(context: Context, upstream: DataSource.Factory, uri: Uri?, key: String): DataSource.Factory {
        val address = uri?.toString() ?: return upstream
        synchronized(keys) { keys[address] = key }
        if (LosslessCheck.isKnown(key) || com.music.spotui.power.PowerMode.saving(context)) return upstream
        val folder = File(context.applicationContext.cacheDir, FOLDER)
        val tap = Tap(address, key, File(folder, "${System.nanoTime()}.bin"))
        val evicted = synchronized(taps) {
            taps[address] = tap
            val old = ArrayList<Tap>()
            while (taps.size > KEEP) {
                val eldest = taps.entries.iterator().next()
                old += eldest.value
                taps.remove(eldest.key)
            }
            old
        }
        // The evicted copies are deleted by the next source that opens, off the main thread.
        evicted.forEach { it.released = true }
        return DataSource.Factory { TapDataSource(upstream.createDataSource(), tap, folder, evicted) }
    }

    /** The result key registered for the stream played as [uri], or null. */
    fun keyFor(uri: Uri?): String? {
        val address = uri?.toString() ?: return null
        return synchronized(keys) { keys[address] }
    }

    /** The kept opening of the stream played as [uri], or null when none is kept. */
    fun find(uri: Uri?): Tap? {
        val address = uri?.toString() ?: return null
        return synchronized(taps) { taps[address] }?.takeUnless { it.released }
    }

    /** Reads the first [length] bytes kept for [tap], or null when they are not all there. */
    internal fun read(tap: Tap, length: Int): ByteArray? {
        if (tap.released || tap.bytes < length) return null
        return runCatching {
            RandomAccessFile(tap.file, "r").use { raf ->
                if (raf.length() < length) return@use null
                ByteArray(length).also { raf.readFully(it) }
            }
        }.getOrNull()
    }

    /** Reads up to [length] bytes from [tap] starting at [position] into [into], or -1 at end. */
    internal fun readRange(tap: Tap, position: Long, into: ByteArray, dstOff: Int, length: Int): Int {
        if (tap.released || position >= tap.bytes || length <= 0) return -1
        val readable = minOf(length.toLong(), tap.bytes - position).toInt()
        if (readable <= 0) return -1
        return runCatching {
            RandomAccessFile(tap.file, "r").use { raf ->
                val max = minOf(raf.length(), tap.bytes)
                if (position >= max) return@use -1
                val take = minOf(readable.toLong(), max - position).toInt()
                raf.seek(position)
                raf.readFully(into, dstOff, take)
                take
            }
        }.getOrDefault(-1)
    }

    /** Deletes the copy kept for [tap]; called on the check's worker thread once it has a result. */
    internal fun release(tap: Tap) {
        tap.released = true
        synchronized(taps) { if (taps[tap.uri] === tap) taps.remove(tap.uri) }
        tap.file.delete()
    }

    /** Passes every call to [upstream] and copies the bytes read from the start of the stream into [tap]. */
    private class TapDataSource(
        private val upstream: DataSource,
        private val tap: Tap,
        private val folder: File,
        private val evicted: List<Tap>,
    ) : DataSource {
        private var out: FileOutputStream? = null
        private var position = 0L

        override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            val length = upstream.open(dataSpec)
            position = dataSpec.position
            if (position == 0L && !tap.released) {
                runCatching {
                    if (!swept) {
                        // Copies left by an earlier process are no longer listed anywhere.
                        swept = true
                        folder.listFiles()?.forEach { it.delete() }
                    }
                    for (old in evicted) old.file.delete()
                    folder.mkdirs()
                    out?.close()
                    tap.bytes = 0L
                    tap.ended = false
                    out = FileOutputStream(tap.file, false)
                }
            }
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = upstream.read(buffer, offset, length)
            val stream = out
            if (stream != null) {
                if (count == C.RESULT_END_OF_INPUT || tap.released) {
                    finishCopy()
                } else if (count > 0 && position == tap.bytes) {
                    val take = minOf(count.toLong(), LIMIT_BYTES - tap.bytes).toInt()
                    if (runCatching { stream.write(buffer, offset, take) }.isSuccess) {
                        tap.bytes += take
                        if (tap.bytes >= LIMIT_BYTES) finishCopy()
                    } else {
                        finishCopy()
                    }
                }
            }
            if (count > 0) position += count
            return count
        }

        private fun finishCopy() {
            runCatching { out?.close() }
            out = null
            tap.ended = true
            if (tap.released) tap.file.delete()
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            runCatching { out?.close() }
            out = null
            upstream.close()
        }
    }
}
