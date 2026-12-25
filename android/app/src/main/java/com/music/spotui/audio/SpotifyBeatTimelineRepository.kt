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
import android.util.LruCache
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The beat timelines of the last few songs, for bars that follow a song whose sound this phone
 * does not play itself. A song the provider has no analysis for is asked about again after five
 * minutes at the earliest.
 */
object SpotifyBeatTimelineRepository {
    private const val TAG = "SpotifyBeatTimeline"
    private const val FAILURE_RETRY_MS = 300_000L

    private val trackIdPattern = Regex("[A-Za-z0-9]{22}")
    private val timelines = LruCache<String, SpotifyBeatTimeline>(4)
    private val failedUntil = LruCache<String, Long>(64)

    /** Several rows can show the same song; the first one asks and the others wait for it. */
    private val asking = Mutex()

    /** The timeline for [trackId] when it has been loaded already. */
    fun cached(trackId: String): SpotifyBeatTimeline? = timelines[trackId]

    /** The timeline for [trackId], or null when the provider has none. */
    suspend fun get(context: Context, trackId: String): SpotifyBeatTimeline? {
        if (!trackIdPattern.matches(trackId)) return null
        return withContext(Dispatchers.IO) { asking.withLock { cached(trackId) ?: load(context, trackId) } }
    }

    private suspend fun load(context: Context, trackId: String): SpotifyBeatTimeline? {
        if ((failedUntil[trackId] ?: 0L) > System.currentTimeMillis()) return null
        if (!SpotifyTokenProvider.ensureToken(context)) return null
        val analysis = Spotify.audioAnalysis(trackId)
        val timeline = analysis.getOrNull()?.let(SpotifyBeatTimeline::from)
        if (timeline != null) {
            timelines.put(trackId, timeline)
        } else {
            failedUntil.put(trackId, System.currentTimeMillis() + FAILURE_RETRY_MS)
            Log.w(TAG, "no analysis for track=$trackId: ${analysis.exceptionOrNull()?.message}")
        }
        return timeline
    }
}
