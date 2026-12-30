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
package com.music.spotui.cache

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.media.PluginStreamBridge
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Upstream for a song that starts from the media cache before its stream address is known.
 *
 * After an app or device restart a cached song's stream address has usually expired, but its
 * cached opening bytes are still valid. Playback reads those bytes from the media cache at once;
 * only when it reaches the first byte that is not cached does the cache open this data source,
 * which then asks [resolver] for a current address and continues from that byte. When the whole
 * song is cached this source is never opened.
 *
 * [resolver] runs on the player's loading thread and may block; it returns null when no stream
 * is available, which surfaces as a playback error so the player can move to the next provider.
 *
 * The player reads only a limited time ahead, so it reaches the first uncached byte shortly before
 * the cached audio runs out. A provider lookup that takes several seconds at that point leaves the
 * player without audio. [Factory] therefore starts one lookup in the background as soon as it is
 * created, and the first [open] uses that result when it is still recent.
 */
@OptIn(UnstableApi::class)
class DeferredStreamDataSource(
    private val label: String,
    private val resolver: () -> Resolved?,
    private val expectedLength: Long,
    private val onLengthMismatch: () -> Unit,
    private val early: EarlyLookup? = null,
) : DataSource {

    /**
     * The provider answered but gave no usable stream for the rest of the song: it returned
     * nothing, or a stream that differs from the cached copy. The player treats this as a
     * failure of that source and continues the song from the next one.
     */
    class SourceUnavailableException(message: String) : IOException(message)

    /**
     * The rest of the song: the source that reads it, opened with [url] or, when that is empty,
     * with the address the player asked for.
     */
    data class Resolved(
        val customDataSource: DataSource,
        val url: String = "",
        val contentLength: Long = -1L,
        val onClose: (() -> Unit)? = null,
    ) {
        companion object {
            /** The address of a URL [stream], read in the ranges it asks for, or null when it has none. */
            fun of(stream: StreamResult): Resolved? {
                val url = stream.streamUrl?.takeIf { it.isNotBlank() } ?: return null
                val source = PluginStreamBridge.httpFactory(stream, USER_AGENT).createDataSource()
                return Resolved(source, url, contentLength = stream.audio?.contentLengthBytes ?: -1L)
            }
        }
    }

    private var delegate: DataSource? = null
    private var delegateOnClose: (() -> Unit)? = null
    private val listeners = ArrayList<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val started = System.nanoTime()
        val resolved = try {
            early?.take() ?: if (Thread.currentThread().isInterrupted) null else resolver()
        } catch (error: Throwable) {
            throw IOException("Could not resolve a stream for $label", error)
        } ?: throw SourceUnavailableException("No stream available for $label")
        if (expectedLength > 0L && resolved.contentLength > 0L && resolved.contentLength != expectedLength) {
            runCatching { resolved.customDataSource.close() }
            runCatching { resolved.onClose?.invoke() }
            onLengthMismatch()
            throw SourceUnavailableException("Stream for $label no longer matches the cached copy")
        }
        Log.i(
            TAG,
            "resolved deferred stream for $label at byte ${dataSpec.position} in ${(System.nanoTime() - started) / 1_000_000L} ms",
        )
        val source = resolved.customDataSource
        listeners.forEach(source::addTransferListener)
        delegate = source
        delegateOnClose = resolved.onClose
        return source.open(if (resolved.url.isBlank()) dataSpec else dataSpec.withUri(Uri.parse(resolved.url)))
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: throw IOException("Deferred stream is not open")

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        val current = delegate
        val cleanup = delegateOnClose
        delegate = null
        delegateOnClose = null
        try {
            current?.close()
        } finally {
            runCatching { cleanup?.invoke() }
        }
    }

    /**
     * One lookup started ahead of time so playback from a cached opening never stalls when the
     * cached prefix runs out. Supports both URL addresses and bridged file-descriptor streams.
     * Call [cancel] when playback switches to another track so any resolved stream is closed cleanly.
     */
    class EarlyLookup(
        private val label: String,
        resolver: () -> Resolved?,
        startDelayMs: Long = DEFAULT_EARLY_DELAY_MS,
        private val waitMs: Long = LOOKUP_WAIT_MS,
    ) {
        private val startedAt = System.nanoTime()
        private val lock = Any()
        @Volatile
        private var cancelled = false
        @Volatile
        private var taken = false
        private var resolvedResult: Resolved? = null

        private val future: Future<Resolved?> = EARLY_POOL.submit<Resolved?> {
            if (startDelayMs > 0L) {
                try {
                    Thread.sleep(startDelayMs)
                } catch (_: InterruptedException) {
                    return@submit null
                }
            }
            if (cancelled) return@submit null
            val result = runCatching(resolver).getOrNull() ?: return@submit null
            synchronized(lock) {
                if (cancelled) {
                    closeResolved(result)
                    null
                } else {
                    resolvedResult = result
                    result
                }
            }
        }

        /** Cancels the lookup and closes any resolved stream that was not handed to [take]. */
        fun cancel() {
            val toClose: Resolved?
            synchronized(lock) {
                if (cancelled) return
                cancelled = true
                toClose = if (!taken) resolvedResult.also { resolvedResult = null } else null
            }
            future.cancel(true)
            if (toClose != null) closeResolved(toClose)
        }

        /** The early result, waiting for a lookup that is still running; null when none is usable. */
        fun take(): Resolved? {
            synchronized(lock) {
                if (taken || cancelled) return null
                taken = true
                resolvedResult?.let { ready ->
                    resolvedResult = null
                    val ageMs = (System.nanoTime() - startedAt) / 1_000_000L
                    if (ageMs <= MAX_AGE_MS) {
                        Log.i(TAG, "using the early stream lookup for $label (${ageMs} ms old)")
                        return ready
                    }
                    closeResolved(ready)
                    return null
                }
            }
            val result = try {
                future.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (_: Throwable) {
                null
            }
            if (result == null) {
                val late: Resolved?
                synchronized(lock) {
                    cancelled = true
                    late = resolvedResult
                    resolvedResult = null
                }
                future.cancel(true)
                if (late != null) closeResolved(late)
                return null
            }
            synchronized(lock) {
                if (cancelled) {
                    if (resolvedResult === result) resolvedResult = null
                    closeResolved(result)
                    return null
                }
                if (resolvedResult === result) resolvedResult = null
            }
            val ageMs = (System.nanoTime() - startedAt) / 1_000_000L
            if (ageMs > MAX_AGE_MS) {
                closeResolved(result)
                return null
            }
            Log.i(TAG, "using the early stream lookup for $label (${ageMs} ms old)")
            return result
        }

        private fun closeResolved(result: Resolved) {
            runCatching { result.customDataSource.close() }
            runCatching { result.onClose?.invoke() }
        }
    }

    /**
     * Factory for [DeferredStreamDataSource]. With [lookAhead], one lookup starts shortly after
     * playback begins so the tail is ready before the cached opening finishes. Call [cancel] when
     * the track stops or switches.
     */
    class Factory(
        private val label: String,
        private val resolver: () -> Resolved?,
        private val expectedLength: Long,
        private val onLengthMismatch: () -> Unit,
        lookAhead: Boolean = false,
        startDelayMs: Long = DEFAULT_EARLY_DELAY_MS,
    ) : DataSource.Factory {
        private val early = if (lookAhead) EarlyLookup(label, resolver, startDelayMs) else null

        /** Cancels any background lookahead started by this factory. */
        fun cancel() {
            early?.cancel()
        }

        override fun createDataSource(): DataSource =
            DeferredStreamDataSource(label, resolver, expectedLength, onLengthMismatch, early)
    }

    companion object {
        private const val TAG = "PlaybackCache"

        /** True when [error] or one of its causes is a [SourceUnavailableException]. */
        @JvmStatic
        fun isSourceUnavailable(error: Throwable?): Boolean =
            generateSequence(error) { it.cause }.take(12).any { it is SourceUnavailableException }
        const val USER_AGENT = "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}"

        /** Brief delay before starting lookahead so the cached intro gets first CPU/IO priority. */
        const val DEFAULT_EARLY_DELAY_MS = 150L

        /** Host of the placeholder address a cached stream carries until it is resolved. */
        const val PLACEHOLDER_HOST = "cache.spotishit.invalid"

        /** An early address older than this is not used; the provider is asked again instead. */
        private const val MAX_AGE_MS = 10L * 60L * 1_000L

        /** How long [EarlyLookup.take] waits for a lookup that is still running. */
        private const val LOOKUP_WAIT_MS = 20_000L

        private val EARLY_POOL: ExecutorService = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Spotishit-early-stream").apply { isDaemon = true }
        }

        fun isPlaceholder(url: String?): Boolean =
            url != null && Uri.parse(url).host == PLACEHOLDER_HOST
    }
}
