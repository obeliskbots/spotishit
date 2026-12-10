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

package com.music.spotui.audio

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAudioAnalysis
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.lyrics.ResourceMap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.jvm.JvmName

/**
 * Loads and caches [SpotifyBeatTimeline]s for provider tracks.
 *
 * Timelines are kept in a small in-memory map, on disk under the app's files directory, and are
 * requested at most once at a time per track. Failed lookups are remembered for five minutes,
 * or for the delay the provider asks for after a rate limit.
 */
object SpotifyBeatTimelineRepository {
    private const val TAG = "SpotifyBeatTimeline"
    private const val CACHE_DIRECTORY = "spotify_beat_analysis"
    private const val FAILURE_RETRY_MS = 300_000L
    private const val MAX_DISK_ENTRIES = 64
    private const val MAX_RATE_LIMIT_RETRIES = 3

    private val trackIdPattern = Regex("[A-Za-z0-9]{22}")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    @Suppress("UNCHECKED_CAST")
    private val cache = ResourceMap.create(8) as ConcurrentHashMap<String, SpotifyBeatTimeline>

    @Suppress("UNCHECKED_CAST")
    private val failureUntil = ResourceMap.create(128) as ConcurrentHashMap<String, Long>

    private val mutex = Mutex()
    private val inFlight = LinkedHashMap<String, Deferred<SpotifyBeatTimeline?>>()

    @Volatile
    private var globalRateLimitedUntilMs: Long = 0L

    /** Returns the in-memory timeline for [trackId], or null when it has not been loaded. */
    fun cached(trackId: String): SpotifyBeatTimeline? = cache[trackId]

    /** Starts a background load for [trackId] when it has a valid identifier and is not cached. */
    fun prefetch(context: Context, trackId: String) {
        if (!trackIdPattern.matches(trackId) || cache.containsKey(trackId)) return
        val appContext = context.applicationContext
        scope.launch { get(appContext, trackId) }
    }

    /**
     * Returns the timeline for [trackId], loading it from disk or the provider when needed.
     * Concurrent callers share one load. Invalid identifiers and recent failures return null.
     */
    suspend fun get(context: Context, trackId: String): SpotifyBeatTimeline? {
        if (!trackIdPattern.matches(trackId)) return null
        cache[trackId]?.let { return it }
        val now = System.currentTimeMillis()
        val failedAt = failureUntil[trackId]
        if ((failedAt != null && failedAt > now) || globalRateLimitedUntilMs > now) return null

        val deferred = mutex.withLock {
            inFlight[trackId] ?: scope.async {
                load(context.applicationContext, trackId)
            }.also { inFlight[trackId] = it }
        }
        try {
            return deferred.await()
        } finally {
            mutex.withLock {
                if (inFlight[trackId] === deferred) inFlight.remove(trackId)
            }
        }
    }

    /** Loads one timeline from disk, then from the provider when the disk has no copy. */
    private suspend fun load(context: Context, trackId: String): SpotifyBeatTimeline? {
        val diskTimeline = readDiskCache(context, trackId)
        if (diskTimeline != null) {
            cache[trackId] = diskTimeline
            Log.d(TAG, "loaded cached track=$trackId beats timeline=${diskTimeline.durationMs}ms")
            return diskTimeline
        }

        if (!SpotifyTokenProvider.ensureToken(context)) return null
        val result = fetchAnalysis(trackId)
        val analysis = result.getOrNull()
        val timeline = analysis?.let(SpotifyBeatTimeline::from)
        if (timeline != null) {
            cache[trackId] = timeline
            failureUntil.remove(trackId)
            analysis?.let { writeDiskCache(context, trackId, it) }
            Log.d(TAG, "loaded track=$trackId beats timeline=${timeline.durationMs}ms")
            return timeline
        }

        val failureDelay = rateLimitDelayMs(result.exceptionOrNull(), 0)
            ?: FAILURE_RETRY_MS
        val deadline = System.currentTimeMillis() + failureDelay
        failureUntil[trackId] = deadline
        if ((result.exceptionOrNull() as? Spotify.SpotifyException)?.statusCode == 429) {
            globalRateLimitedUntilMs = maxOf(globalRateLimitedUntilMs, deadline)
        }
        Log.w(TAG, "analysis unavailable for track=$trackId", result.exceptionOrNull())
        return null
    }

    /**
     * Requests the provider analysis for [trackId]. A rate-limited request is not retried inside
     * the same call when the endpoint is backed off, preventing multi-row burst retries.
     */
    private suspend fun fetchAnalysis(trackId: String): Result<SpotifyAudioAnalysis> {
        val result = Spotify.audioAnalysis(trackId)
        if (result.isFailure) {
            val error = result.exceptionOrNull() as? Spotify.SpotifyException
            if (error?.statusCode == 429) {
                val retrySec = error.retryAfterSec.takeIf { it > 0L } ?: 60L
                globalRateLimitedUntilMs = maxOf(
                    globalRateLimitedUntilMs,
                    System.currentTimeMillis() + retrySec * 1000L,
                )
            }
        }
        return result
    }

    /**
     * Returns the delay before retrying a rate-limited request, or null when [error] is not a
     * rate limit or [retriesCompleted] has reached the retry limit.
     */
    @JvmName("rateLimitDelayMs\$app_release")
    fun rateLimitDelayMs(error: Throwable?, retriesCompleted: Int): Long? {
        val spotifyError = error as? Spotify.SpotifyException ?: return null
        if (spotifyError.statusCode != 429 || retriesCompleted >= MAX_RATE_LIMIT_RETRIES) return null
        val retryAfter = spotifyError.retryAfterSec.takeIf { it > 0L } ?: 2L
        return (retryAfter + 1L) * 1000L
    }

    /** Reads and parses the disk copy for [trackId]; an invalid file is deleted. */
    private fun readDiskCache(context: Context, trackId: String): SpotifyBeatTimeline? {
        val file = File(cacheDirectory(context), "$trackId.json")
        if (!file.isFile) return null
        val timeline = runCatching {
            SpotifyBeatTimeline.from(json.decodeFromString<SpotifyAudioAnalysis>(file.readText()))
        }.onFailure {
            Log.w(TAG, "discarding invalid cached analysis track=$trackId", it)
            file.delete()
        }.getOrNull()
        return timeline
    }

    /** Writes [analysis] for [trackId] atomically and trims the oldest disk entries. */
    private fun writeDiskCache(context: Context, trackId: String, analysis: SpotifyAudioAnalysis) {
        runCatching {
            val directory = cacheDirectory(context)
            val file = File(directory, "$trackId.json")
            val temporary = File(directory, "$trackId.json.tmp")
            temporary.writeText(json.encodeToString(SpotifyAudioAnalysis.serializer(), analysis))
            if (file.exists() && !file.delete()) {
                throw IllegalStateException("Could not replace cached analysis")
            }
            if (!temporary.renameTo(file)) {
                temporary.copyTo(file, overwrite = true)
                temporary.delete()
            }
            directory.listFiles { entry -> entry.extension == "json" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(MAX_DISK_ENTRIES)
                ?.forEach { it.delete() }
        }.onFailure {
            Log.w(TAG, "could not persist analysis track=$trackId", it)
        }
    }

    private fun cacheDirectory(context: Context): File =
        File(context.filesDir, CACHE_DIRECTORY).apply { mkdirs() }
}
