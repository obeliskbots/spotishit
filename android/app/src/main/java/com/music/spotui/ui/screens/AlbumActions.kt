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

import android.content.Context
import android.content.Intent
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistReleasesRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice

/** What the buttons, chips, rows and menus of an album page do. The page tells it what it [shows], as a playlist page does. */
internal class AlbumActions(
    private val context: Context,
    private val navController: NavController,
    private val model: AlbumViewModel,
    private val player: PlayerViewModel,
) {
    private lateinit var album: ShownAlbum
    private lateinit var library: AlbumInLibrary
    private var savedIds: Set<Int>? = null
    private var skipUnavailable = false

    fun shows(album: ShownAlbum, library: AlbumInLibrary, savedIds: Set<Int>?, skipUnavailable: Boolean) {
        this.album = album
        this.library = library
        this.savedIds = savedIds
        this.skipUnavailable = skipUnavailable
    }

    /** Starts or pauses the album, as the play control of a playlist does ([PlaylistActions.play]). */
    fun play() {
        val songs = album.songs
        val current = songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) }
        if (current) model.continueList(songs)
        if (current && model.currentSongPlayingState.value) {
            model.setPlaying(false)
        } else if (current) {
            model.setPlaying(true)
        } else if (songs.isNotEmpty()) {
            model.updateQueue(songs)
            val first = PlaybackTransitionGuard.startIndex(songs, skipUnavailable).coerceAtLeast(0)
            start(songs[first], first)
        }
    }

    /** Plays row [index] of the rows [shown], or the next one that can play. */
    fun playRow(shown: List<SongsModel>, index: Int) {
        val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable) ?: return
        model.updateQueue(shown)
        start(shown[target], target)
    }

    private fun start(song: SongsModel, index: Int) {
        model.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, album.name)
        SongPlayer.playChosen(song.url, context)
        NativePrefetch.row(song)
    }

    fun queue(song: SongsModel) = player.addToQueue(song)

    fun queueAll(songs: List<SongsModel>) = player.addAllToQueue(songs)

    fun download() = DownloadPanel.show(context, album.songs, savedIds, title = album.name)

    fun toggleSaved() = library.toggle(context, album)

    fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://open.spotify.com/album/${album.id}")
            putExtra(Intent.EXTRA_SUBJECT, album.name)
        }
        runCatching { context.startActivity(Intent.createChooser(send, Lang.t("Share"))) }
            .onFailure { AppNotice.error(Lang.t("No app can share this link")) }
    }

    /** Opens the previews of the songs; the album's own feed of them is only for its own order, [ordered]. */
    fun preview(ordered: Boolean) = PlaylistPreviews.open(
        navController,
        PlaylistPreviews.Request(
            album.name,
            album.songs,
            source = PlaylistPreviews.Source(SpotifyWatchFeed.ALBUM, album.id, ordered = ordered).takeIf { album.id.isNotBlank() },
        ),
    )

    fun openArtist(artist: AlbumArtist) = navController.navigate(artistRoute(artist.name, artist.id))

    fun openReleasesOf(artist: AlbumArtist) = navController.navigate(artistReleasesRoute(artist.name, artist.id))

    fun openRelease(release: AlbumsModel) =
        navController.navigate(albumRoute(release.name, release.artists, release.time, release.spotifyId))

    fun showCode() = SpotifyCodeState.show("spotify:album:${album.id}", album.name, album.artistLine, album.cover)

    fun back() {
        navController.navigateUp()
    }
}
