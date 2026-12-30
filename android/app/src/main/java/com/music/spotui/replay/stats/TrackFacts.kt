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
package com.music.spotui.replay.stats

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Catalog facts about Spotify tracks that Replay files listening under: the lead artist's id,
 * the album's id and name, the cover and the length.
 *
 * A queue entry carries the album name but not the artist or album ids, and the play log
 * carries neither ids nor artwork. Both are filled in here from the catalog query the web
 * player uses for the rows of a playlist (`decorateContextTracks`), which answers up to
 * [Spotify.TRACKS_PER_DECORATE] tracks per request and works with the anonymous catalog token.
 * Requests are made one at a time and [REQUEST_SPACING_MS] apart, and a rate-limit answer
 * pauses all lookups for the time Spotify asks for.
 *
 * Answers are kept in memory for the life of the process. Replay stores the ids in its month
 * files as soon as they are known, so nothing here needs to survive a restart.
 */
object TrackFacts {

    /** What the catalog says about one track. Any field can be missing. */
    data class Facts(
        val artistId: String?,
        val albumId: String?,
        val albumName: String?,
        val art: String?,
        val durationMs: Long,
        /** The lead artist's name as the catalog spells it, for names that contain a comma or "&". */
        val artistName: String? = null,
    )

    private val known = ConcurrentHashMap<String, Facts>()

    /** Ids the catalog did not answer for, with the time of the attempt. */
    private val missed = ConcurrentHashMap<String, Long>()

    /** Ids queued by [request] for the next batch. */
    private val pending = ConcurrentHashMap.newKeySet<String>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requestLock = Mutex()

    @Volatile
    private var drain: Job? = null

    /** No request is sent before this time (elapsed wall clock), after a rate-limit answer. */
    @Volatile
    private var pausedUntil = 0L

    /** What is known about [trackId], without asking anything. */
    fun known(trackId: String): Facts? = known[trackId]

    /**
     * Queues [trackIds] for the next batch, except those that are known, were asked about recently
     * or are not Spotify track ids. Ids queued within [BATCH_DELAY_MS] of each other share a request.
     */
    fun request(context: Context, trackIds: Collection<String>) {
        val added = pending.addAll(trackIds.filter(::isMissing))
        if (drain?.isActive == true) return
        if (!added && pending.isEmpty()) return
        val app = context.applicationContext
        drain = scope.launch {
            delay(BATCH_DELAY_MS)
            try {
                while (pending.isNotEmpty()) {
                    val batch = pending.take(Spotify.TRACKS_PER_DECORATE)
                    pending.removeAll(batch.toSet())
                    if (!fetch(app, batch)) break
                }
            } catch (error: Exception) {
                android.util.Log.w("Spotishit", "track facts not read", error)
                pending.clear()
            }
        }
    }

    /**
     * Looks up every id in [trackIds] that is not known yet, in batches, and returns what is
     * known about all of them afterwards. Stops early, without failing, when the catalog cannot
     * be reached or asks for a pause.
     */
    suspend fun lookup(context: Context, trackIds: Collection<String>): Map<String, Facts> {
        val app = context.applicationContext
        val wanted = trackIds.filter(::isMissing).distinct()
        for ((index, batch) in wanted.chunked(Spotify.TRACKS_PER_DECORATE).withIndex()) {
            if (index > 0) delay(REQUEST_SPACING_MS)
            if (!fetch(app, batch)) break
        }
        return trackIds.mapNotNull { id -> known[id]?.let { id to it } }.toMap()
    }

    /** One catalog request. Returns false when further requests should wait. */
    private suspend fun fetch(context: Context, batch: List<String>): Boolean = requestLock.withLock {
        val wait = pausedUntil - System.currentTimeMillis()
        if (wait > 0) return@withLock false
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return@withLock false
        val result = Spotify.tracksMetadata(batch)
        val tracks = result.getOrElse { error ->
            val limited = error as? Spotify.SpotifyException
            if (limited?.statusCode == 429) {
                val seconds = limited.retryAfterSec.coerceIn(MIN_PAUSE_S, MAX_PAUSE_S)
                pausedUntil = System.currentTimeMillis() + seconds * 1000
            }
            Log.w(TAG, "Track lookup failed for ${batch.size} tracks: ${error.javaClass.simpleName}")
            return@withLock false
        }
        val now = System.currentTimeMillis()
        tracks.forEach { track ->
            known[track.id] = Facts(
                artistId = track.artists.firstOrNull()?.id?.takeIf { it.isNotBlank() },
                albumId = track.album?.id?.takeIf { it.isNotBlank() },
                albumName = track.album?.name?.takeIf { it.isNotBlank() },
                art = track.album?.images?.maxByOrNull { it.width ?: 0 }?.url?.takeIf { it.isNotBlank() },
                durationMs = track.durationMs.toLong(),
                artistName = track.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() },
            )
        }
        // Misses older than the retry time no longer matter; dropping them keeps the table small.
        missed.values.removeIf { now - it >= MISS_RETRY_MS }
        batch.filterNot { known.containsKey(it) }.forEach { missed[it] = now }
        delay(REQUEST_SPACING_MS)
        true
    }

    private fun isMissing(trackId: String): Boolean =
        isTrackId(trackId) && !known.containsKey(trackId) && !recentlyMissed(trackId)

    private fun recentlyMissed(trackId: String): Boolean =
        missed[trackId]?.let { System.currentTimeMillis() - it < MISS_RETRY_MS } == true

    /** Whether [id] looks like a Spotify track id: 22 base-62 characters. */
    fun isTrackId(id: String): Boolean = SPOTIFY_ID.matches(id)

    private val SPOTIFY_ID = Regex("[0-9A-Za-z]{22}")

    private const val TAG = "ReplayTracks"
    private const val BATCH_DELAY_MS = 3_000L
    private const val REQUEST_SPACING_MS = 1_500L
    private const val MISS_RETRY_MS = 6 * 60 * 60 * 1000L
    private const val MIN_PAUSE_S = 30L
    private const val MAX_PAUSE_S = 30 * 60L
}
