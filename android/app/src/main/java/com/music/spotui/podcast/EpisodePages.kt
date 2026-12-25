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
package com.music.spotui.podcast

import android.content.Context
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.ui.navigation.episodeRoute

/**
 * Opens episode pages. What the list an episode was opened from knows of it is kept for a moment,
 * so the page shows its cover, title and show at once and its play button goes on with the
 * episodes after it, as the play button of the row does.
 */
object EpisodePages {
    private const val KEPT = 24

    /** An episode as a list knows it, with the queue that starts at it. */
    class Known(val episode: EpisodeInfo, val queue: List<SongsModel>)

    private val known = LinkedHashMap<String, Known>()

    /** Opens the page of [episode]; [queue] is what its play button plays, beginning with the episode. */
    fun open(navController: NavController, episode: EpisodeInfo, queue: List<SongsModel> = listOf(episode.song)) {
        remember(episode, queue)
        navController.navigate(episodeRoute(episode.id, episode.title))
    }

    /** Opens the page of the episode that [song] plays; does nothing for other songs. */
    @JvmStatic
    fun open(navController: NavController, song: SongsModel) {
        val route = route(song) ?: return
        navController.navigate(route)
    }

    /** The route of the page of the episode that [song] plays, or null for other songs. */
    @JvmStatic
    fun route(song: SongsModel): String? {
        val id = EpisodeNow.episodeId(song.url) ?: return null
        if (known(id) == null) remember(infoOf(song), listOf(song))
        return episodeRoute(id, song.title)
    }

    /** The address that shares [episodeId]. */
    @JvmStatic
    fun link(episodeId: String): String = "https://open.spotify.com/episode/$episodeId"

    /** What is kept of [episodeId], or null. */
    fun known(episodeId: String): Known? = synchronized(known) { known[episodeId] }

    /** What the list of downloads tells about [episodeId], or null when it is not saved. Reads the disk; call off the main thread. */
    fun saved(context: Context, episodeId: String): EpisodeInfo? =
        getIndexedDownloadEntries(context).firstOrNull { (song, _) -> EpisodeNow.episodeId(song.url) == episodeId }?.let { infoOf(it.first) }

    private fun remember(episode: EpisodeInfo, queue: List<SongsModel>) = synchronized(known) {
        known.remove(episode.id)
        known[episode.id] = Known(episode, queue)
        while (known.size > KEPT) known.remove(known.keys.first())
    }

    /** What a queue entry tells about its episode. */
    internal fun infoOf(song: SongsModel) = EpisodeInfo(
        id = EpisodeNow.episodeId(song.url).orEmpty(),
        title = song.title,
        description = "",
        durationMs = song.durationMs.toLong(),
        releaseDate = "",
        cover = song.coverUri,
        showId = "",
        showName = song.singer,
        explicit = song.explicit,
        playable = true,
        song = song,
    )
}
