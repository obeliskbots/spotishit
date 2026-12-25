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

package com.music.spotui.playlistedit

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Which of the listener's playlists hold a song, for the save sheet.
 *
 * The answer comes from the playlist service, which reports it for every playlist in one request,
 * and is kept for ten minutes. A change made in the app is put over the answers at once, and for
 * half a minute over answers that arrive after it, because the service can report the state before
 * the change for a few seconds.
 */
internal object SongPlaylists {
    private const val TAG = "SpotishitSaves"
    private const val KEEP_MS = 10 * 60_000L
    private const val SETTLE_MS = 30_000L
    private const val MAX_SONGS = 200

    private class Answer(val generation: Long, val at: Long, val holds: Set<String>)
    private class Change(val generation: Long, val at: Long, val present: Boolean)

    private val answers = ConcurrentHashMap<String, Answer>()
    private val changes = ConcurrentHashMap<Pair<String, String>, Change>()

    private fun now(): Long = System.nanoTime() / 1_000_000L

    /** The ids of the playlists known to hold [trackId], or null when the service was not asked yet. */
    fun known(trackId: String): Set<String>? {
        val answer = answers[trackId]?.takeIf { it.generation == HomeCache.generation() && now() - it.at < KEEP_MS } ?: return null
        return withChanges(trackId, answer.holds, answer.at)
    }

    /** [holds] with the changes made in the app since [readAt], or shortly before it. */
    fun withChanges(trackId: String, holds: Set<String>, readAt: Long = now()): Set<String> {
        val generation = HomeCache.generation()
        val mine = changes.filterKeys { it.first == trackId }.filterValues { it.generation == generation && it.at > readAt - SETTLE_MS }
        if (mine.isEmpty()) return holds
        val out = holds.toHashSet()
        for ((key, change) in mine) if (change.present) out.add(key.second) else out.remove(key.second)
        return out
    }

    /**
     * The songs of [trackIds] that each playlist of [playlistIds] does not hold yet, so that none is
     * added to a playlist twice. For one song the playlist service is asked when the app does not
     * have all songs of a playlist; for several, only the songs the app knows of count.
     */
    suspend fun missing(context: Context, playlistIds: List<String>, trackIds: List<String>): Map<String, List<String>> {
        val single = trackIds.singleOrNull()
        val holds = single?.let { id ->
            known(id) ?: if (playlistIds.all(::isComplete)) null else read(context, id)
        }
        return playlistIds.associateWith { playlistId ->
            val present = when {
                holds != null -> if (playlistId in holds) trackIds.toSet() else emptySet()
                else -> HomeCache.playlistSongs[playlistId]?.mapTo(HashSet()) { it.spotifyTrackId }.orEmpty()
            }
            trackIds.filter { it !in present }
        }
    }

    private fun isComplete(playlistId: String): Boolean =
        HomeCache.playlistSongs[playlistId]?.let { HomeCache.isComplete("playlist:$playlistId", it) } == true

    /** Records that the songs [trackIds] were added to [playlistId] or removed from it. */
    fun changed(playlistId: String, trackIds: Collection<String>, present: Boolean) {
        val change = Change(HomeCache.generation(), now(), present)
        for (id in trackIds) if (id.isNotBlank()) changes[id to playlistId] = change
    }

    /** Keeps an answer of the playlist service, and returns it with the changes made in the app. */
    fun keep(trackId: String, holds: Set<String>, generation: Long = HomeCache.generation()): Set<String> {
        if (answers.size >= MAX_SONGS) answers.clear()
        val at = now()
        changes.entries.removeAll { at - it.value.at > KEEP_MS }
        answers[trackId] = Answer(generation, at, holds)
        return withChanges(trackId, holds, at)
    }

    /** Asks the playlist service which playlists hold [trackId]. Null when it could not answer. */
    suspend fun read(context: Context, trackId: String): Set<String>? = withContext(Dispatchers.IO) {
        val generation = HomeCache.generation()
        runCatching {
            check(SpotifyTokenProvider.ensureToken(context.applicationContext)) { "not signed in" }
            val holds = Spotify.savePlaces(trackId).getOrThrow().filter { it.holds }.mapTo(HashSet()) { it.id }
            if (HomeCache.generation() != generation) return@runCatching null
            keep(trackId, holds, generation)
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "reading the playlists of $trackId failed: ${it.message}")
        }.getOrNull()
    }
}
