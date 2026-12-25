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

package com.music.spotui.suggest

import android.content.Context
import android.util.Log
import com.metrolist.spotify.SpotifySuggestions
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.dj.DjReelTaste
import com.music.spotui.preview.ReelTaste
import com.music.spotui.stream.Lang
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** A playlist shown under "You might also like". */
data class SimilarPlaylist(val id: String, val name: String, val description: String, val cover: String)

/**
 * The playlists shown at the end of a playlist that belongs to someone else: the ones the catalogue
 * calls similar, with those moved forward whose text names artists the listener likes.
 */
object SimilarPlaylists {
    private const val TAG = "SpotishitSuggest"

    /** How many playlists are shown: three rows of two. */
    const val SHOWN = 6
    private const val TASTE_MS = 3_000L

    private val kept = ConcurrentHashMap<String, List<SimilarPlaylist>>()

    init {
        HomeCache.addRetireListener(Runnable { kept.clear() })
    }

    /** The playlists read for [playlistId] earlier in this session, or null. */
    fun held(playlistId: String): List<SimilarPlaylist>? = kept[playlistId]

    /** Reads the playlists for [playlistId]; empty when the catalogue has none or cannot be reached. */
    suspend fun read(context: Context, playlistId: String): List<SimilarPlaylist> {
        held(playlistId)?.let { return it }
        val generation = HomeCache.generation()
        return withContext(Dispatchers.IO) {
            runCatching {
                val app = context.applicationContext
                check(SpotifyTokenProvider.ensureToken(app)) { "not signed in" }
                coroutineScope {
                    val taste = async { runCatching { DjReelTaste.load(app, TASTE_MS) }.getOrNull() ?: ReelTaste.None }
                    val near = like(playlistId)
                    // The playlists like the two closest ones widen the choice for the listener's taste.
                    val further = near.take(2).map { async { runCatching { like(it.id) }.getOrDefault(emptyList()) } }.awaitAll()
                    order(near, further.flatten().filter { it.id != playlistId }, taste.await()).take(SHOWN)
                }
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "playlists like $playlistId failed: ${it.message}")
            }.getOrNull()?.also { if (it.isNotEmpty() && HomeCache.generation() == generation) kept[playlistId] = it }.orEmpty()
        }
    }

    private suspend fun like(playlistId: String): List<SimilarPlaylist> =
        SpotifySuggestions.similarPlaylists(playlistId, Lang.tag(), Locale.getDefault().country).getOrThrow()
            .map { SimilarPlaylist(it.id, it.name, it.description.orEmpty(), it.images.firstOrNull()?.url.orEmpty()) }

    /**
     * The playlists in the order they are shown: those [near] in the catalogue's order, then those
     * [further] away, each moved forward when its text names artists the listener likes.
     */
    internal fun order(near: List<SimilarPlaylist>, further: List<SimilarPlaylist>, taste: ReelTaste): List<SimilarPlaylist> {
        fun List<SimilarPlaylist>.scored(base: Double) = mapIndexed { place, playlist ->
            playlist to base - PLACE_COST * place + LIKING * liking(playlist.description, taste)
        }
        return (near.scored(1.0) + further.scored(FURTHER))
            .filter { (playlist, _) -> playlist.name.isNotBlank() && playlist.cover.isNotBlank() }
            .distinctBy { (playlist, _) -> playlist.id }
            .sortedByDescending { (_, score) -> score }
            .map { (playlist, _) -> playlist }
    }

    private const val PLACE_COST = 0.05
    private const val FURTHER = 0.6
    private const val LIKING = 0.6

    /** The strongest liking for an artist named in a description such as "With Ana, Ben, Cleo and more". */
    private fun liking(description: String, taste: ReelTaste): Double =
        NAMES.split(description).filter { it.isNotBlank() }.maxOfOrNull { taste.artistAffinity(it) }?.coerceAtLeast(0.0) ?: 0.0

    /** What stands between the names in a playlist's description. */
    private val NAMES = Regex(",|\\.|&|\\b(?:with|and more|and|cover|featuring|feat)\\b[:.]?", RegexOption.IGNORE_CASE)
}
