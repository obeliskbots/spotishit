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

package com.music.spotui.data.api

import android.content.Context
import com.bumptech.glide.Glide
import com.metrolist.spotify.Spotify
import com.music.spotui.lyrics.ResourceMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

/**
 * Cover art for the Search "Browse all" tiles. Each category box shows the cover
 * of the top playlist that matches its name, tilted in the corner, like the
 * Spotify web player.
 *
 * A cover is looked up once per category with a one-result playlist search and
 * kept in a bounded in-memory cache for the app session. Concurrent requests for
 * the same category share one lookup. Found covers are preloaded with Glide so
 * the tile renders without a second wait.
 */
object BrowseTileImages {

    /** Maximum number of categories whose cover URL is kept in memory. */
    private const val CACHE_LIMIT = 128

    /** Number of categories looked up together by [prefetchSearchSection]. */
    private const val PREFETCH_CHUNK = 3

    @Suppress("UNCHECKED_CAST")
    private val cache = ResourceMap.create(CACHE_LIMIT) as ConcurrentHashMap<String, String>

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String>>()

    private val searchBrowseQueries = listOf(
        "Top hits",
        "Podcast",
        "Discover weekly",
        "New releases",
        "Pop",
        "Hip hop",
        "Rock",
        "Latin",
        "Country",
        "R&B",
        "K-pop",
        "Indie",
        "Electronic dance",
        "Metal",
        "Chill",
        "Top charts",
        "Workout",
        "Jazz",
    )

    /**
     * Returns the cover URL for a browse category, or an empty string when no
     * cover is available (no token, no matching playlist, or no image).
     *
     * A value already in the cache is returned without a request. When another
     * caller is already looking the category up, this call waits for that result.
     * Failures propagate after any waiting callers have been released with an
     * empty result.
     */
    suspend fun coverFor(context: Context, genre: String): String {
        cache[genre]?.let { return it }

        val request = CompletableDeferred<String>()
        val active = inFlight.putIfAbsent(genre, request)
        if (active != null) return active.await()

        try {
            val appContext = context.applicationContext
            val url: String = if (SpotifyTokenProvider.ensurePublicCatalogToken(appContext)) {
                val found = Spotify.search(genre, types = listOf("playlist"), limit = 1).getOrNull()
                found?.playlists?.items?.firstOrNull()?.images?.firstOrNull()?.url.orEmpty()
            } else {
                ""
            }
            if (url.isNotBlank()) {
                cache[genre] = url
                Glide.with(context).load(url).preload()
            }
            request.complete(url)
            return url
        } catch (error: Throwable) {
            request.complete("")
            throw error
        } finally {
            inFlight.remove(genre, request)
        }
    }

    /**
     * Looks up covers for every browse category, three at a time, so that the
     * Search tiles can show artwork when they first appear. Returns once every
     * category has finished.
     */
    suspend fun prefetchSearchSection(context: Context) {
        coroutineScope {
            searchBrowseQueries.chunked(PREFETCH_CHUNK).forEach { chunk ->
                chunk.map { genre -> async { coverFor(context, genre) } }.awaitAll()
            }
        }
    }
}
