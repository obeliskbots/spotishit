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

package com.music.spotui.preview

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.api.SpotifyTokenProvider
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the preview feed shows about a song beyond its name: its artists with their pictures and
 * follower counts, its tags, its clip and its Canvas video. The answers of [SpotifyWatchFeed] are
 * kept in memory while the app runs, so a song seen before needs no further request. Without a
 * signed-in session nothing is requested, and the feed shows the song's own name and artist.
 */
object ReelDetails {
    private const val TAG = "SpotishitReel"
    private const val KEEP = 600
    private const val PAUSE_MS = 60_000L

    private val memory = LruCache<String, SpotifyWatchFeed.Item>(KEEP)

    /** Songs the service has no preview of, so they are asked for once. */
    private val missing: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** After a failed request (for example while offline) no new one is sent until this time. */
    @Volatile
    private var pausedUntil = 0L

    /** The details of the song [id] when they are known. */
    fun cached(id: String): SpotifyWatchFeed.Item? = memory.get(id)

    /** Keeps the songs of an answer. */
    private fun keep(items: List<SpotifyWatchFeed.Item>) = items.forEach { memory.put(it.trackId, it) }

    /** The details of the song [id], or null when the service has none or cannot be reached. */
    suspend fun find(context: Context, id: String): SpotifyWatchFeed.Item? {
        cached(id)?.let { return it }
        if (id in missing || !ready(context)) return null
        return withContext(Dispatchers.IO) { SpotifyWatchFeed.track(id) }.fold(
            onSuccess = {
                keep(listOf(it))
                it
            },
            onFailure = {
                if ((it as? Spotify.SpotifyException)?.statusCode == 404) missing += id else failed(it)
                null
            },
        )
    }

    /** One answer of the feed [kind] of [id], or null when it cannot be loaded. */
    suspend fun page(context: Context, kind: String, id: String, next: ByteArray?): SpotifyWatchFeed.Page? {
        if (!ready(context)) return null
        return withContext(Dispatchers.IO) { SpotifyWatchFeed.page(kind, id, next) }
            .onSuccess { keep(it.items) }
            .onFailure(::failed)
            .getOrNull()
    }

    private suspend fun ready(context: Context): Boolean =
        SystemClock.elapsedRealtime() >= pausedUntil && SpotifyTokenProvider.ensureToken(context)

    private fun failed(error: Throwable) {
        pausedUntil = SystemClock.elapsedRealtime() + PAUSE_MS
        Log.i(TAG, "preview details unavailable: ${error.message}")
    }
}
