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

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.music.spotui.plugin.api.v1.AudioMetadata
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/** How many bytes a copy of the whole song asks for. */
internal const val WHOLE_SONG: Long = C.LENGTH_UNSET.toLong()

/**
 * The entry of the playback cache a stream is copied to: its [key], the [length] of the stream when
 * it is known, and the first [wantedBytes] that are needed, or [WHOLE_SONG].
 */
internal class CacheTarget(val key: String, val length: Long, val wantedBytes: Long) {
    /** What is copied, no more than the stream has. */
    val bytes: Long = if (wantedBytes > 0L && length > 0L) minOf(wantedBytes, length) else wantedBytes
    val isWhole: Boolean get() = bytes <= 0L
}

/** The copies that are written to the playback cache now. A song the listener taps ends those of other songs. */
@OptIn(UnstableApi::class)
internal class CacheWrites {
    private val running = ConcurrentHashMap<CacheWriter, PrefetchJob>()
    private val workerBuffer = ThreadLocal<ByteArray>()

    /** Ends the copies of every song but [trackId]. */
    fun cancelOthers(trackId: String) {
        for ((writer, job) in running) {
            if (job.trackId != trackId) writer.cancel()
        }
    }

    fun cancelAll() {
        for (writer in running.keys) runCatching { writer.cancel() }
    }

    /**
     * Whether a stream still has to be copied to [target]: the cache takes it and does not hold
     * the wanted bytes yet. What is known of its [audio] is recorded.
     */
    fun accepts(context: Context, job: PrefetchJob, target: CacheTarget, audio: AudioMetadata?): Boolean {
        // A different copy that a player reads now stays, and this stream is not cached ahead.
        if (!PlaybackCache.admitStream(context, target.key, target.length)) {
            job.log("copy in use")
            return false
        }
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = target.key,
            length = target.length,
            mimeType = audio?.mimeType,
            qualityLabel = audio?.qualityLabel,
            container = audio?.container,
        )
        return !isCached(context, target.key, target.wantedBytes)
    }

    /** Whether the cache holds the first [wantedBytes] of [key], or all of it. */
    fun isCached(context: Context, key: String, wantedBytes: Long): Boolean {
        val have = PlaybackCache.cachedPrefixBytes(context, key)
        if (have <= 0L) return false
        val length = PlaybackCache.contentLength(context, key)
        if (length > 0L && have >= length) return true
        return wantedBytes > 0L && have >= wantedBytes
    }

    /**
     * Copies the stream at [uri], read through [upstream], to [target], unless the copy is
     * cancelled. [sourceName] names the source in the log.
     */
    fun write(
        context: Context, job: PrefetchJob, target: CacheTarget, uri: Uri, upstream: DataSource, sourceName: String?,
    ) {
        val cache = PlaybackCache.cache(context)
        val source = CacheDataSource(
            cache,
            upstream,
            FileDataSource(),
            PlaybackCache.sinkFactory(cache).createDataSink(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(target.key)
            .setPosition(0L)
            .setLength(if (target.isWhole) WHOLE_SONG else target.bytes)
            .build()
        val writer = CacheWriter(source, spec, temporaryBuffer(context), null)
        running[writer] = job
        val started = System.nanoTime()
        try {
            writer.cache()
            written(context, job, target, sourceName, (System.nanoTime() - started) / 1_000_000L)
        } catch (_: InterruptedIOException) {
            // Another song is needed first; what was copied so far stays in the cache.
        } finally {
            running.remove(writer)
            runCatching { source.close() }
        }
    }

    private fun written(context: Context, job: PrefetchJob, target: CacheTarget, sourceName: String?, ms: Long) {
        val cached = PlaybackCache.cachedPrefixBytes(context, target.key)
        if (target.isWhole && target.length <= 0L && cached > 0L) {
            PlaybackCache.recordContentLength(context, target.key, cached)
        }
        if (PlaybackCache.isFullyCached(context, target.key)) {
            PlaybackCache.evictDuplicateProviders(context, job.trackId, target.key)
            PlaybackCache.notifyCacheUpdated()
        }
        PlaybackCache.scheduleSweep()
        val what = if (target.isWhole) "whole song" else "intro"
        val via = sourceName?.let { "via $it " }.orEmpty()
        Log.i(PREFETCH_TAG, "cached $what of '${job.song.title}' $via(${job.tier}, ${CacheSettings.format(cached)}) in $ms ms")
    }

    private fun temporaryBuffer(context: Context): ByteArray {
        val targetSize = if (BackgroundBudget.lowEndDevice(context)) 32 * 1024 else 64 * 1024
        val existing = workerBuffer.get()
        if (existing != null && existing.size == targetSize) return existing
        return ByteArray(targetSize).also { workerBuffer.set(it) }
    }
}
