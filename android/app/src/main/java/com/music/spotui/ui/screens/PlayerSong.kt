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

package com.music.spotui.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.audiobook.BookRef
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.ui.viewmodel.PlayerViewModel

/** The song Now Playing shows, its place in the queue and what kind of recording it is. */
internal class PlayerSong(
    val id: Int,
    val title: String,
    val singer: String,
    /** The album the song belongs to, which can be another one than the list it plays from. */
    val album: String,
    val cover: String,
    /**
     * The list the listener started (the tracks of an album, search results, liked songs), stored
     * when a song of it was tapped.
     */
    val queue: List<SongsModel>,
    /** The row of the song in [queue], or -1. */
    val row: Int,
    /** The public-domain audiobook that the song is a chapter of. */
    val book: BookRef?,
) {
    /** The page of the song among the covers; 0 also while the queue and the song do not line up yet. */
    val page: Int = row.coerceAtLeast(0)

    /** The song as the queue holds it. */
    val track: SongsModel? = queue.getOrNull(row)

    /**
     * Set for a podcast episode, which gets the official app's episode layout: captions, chapters,
     * podcast transport buttons and the comment and about cards.
     */
    val episodeId: String? = EpisodeNow.episodeId(track?.url)

    /** A chapter of a public-domain audiobook gets the spoken-word buttons and names its book. */
    val chapter: Boolean = FreeAudiobooks.isChapter(track?.url)
    val spoken: Boolean = episodeId != null || chapter

    /**
     * The catalog track of the song, for the lyrics strip and the music video; empty for local
     * files, episodes and other entries without one.
     */
    val trackId: String = track.resolvedSpotifyTrackId()
    val durationMs: Long = track?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L

    /** What an episode has beside its sound, as far as it is loaded; see [EpisodeNow.show]. */
    val episode: EpisodeNow.Extras?
        get() = if (episodeId == null) null else EpisodeNow.current?.takeIf { it.episodeId == episodeId }
}

/** The [PlayerSong] that plays now. */
@Composable
internal fun rememberPlayerSong(player: PlayerViewModel): PlayerSong {
    val context = LocalContext.current
    val id = player.currentSongId.value
    val title = player.currentSongTitle.value
    val singer = player.currentSongSinger.value
    val album = player.songAlbum.value
    val cover = player.currentSongCoverUri.value
    val queue = player.queue.value
    val selected = player.currentSongIndex.value
    // The selected copy counts when the queue holds the playing song more than once.
    val row = remember(queue, id, selected) {
        selected.takeIf { it in queue.indices && queue[it].id == id } ?: queue.indexOfFirst { it.id == id }
    }
    val address = queue.getOrNull(row)?.url
    val book = remember(address) { FreeAudiobooks.refFor(context, address) }
    return remember(id, title, singer, album, cover, queue, row, book) {
        PlayerSong(id, title, singer, album, cover, queue, row, book)
    }
}

internal fun SongsModel?.resolvedSpotifyTrackId(): String =
    this?.spotifyTrackId?.takeIf { it.isNotBlank() }
        ?: this?.url?.takeIf { it.startsWith("spotify:track:") }
            ?.removePrefix("spotify:track:")?.substringBefore('|')?.substringBefore('?')
            .orEmpty()
