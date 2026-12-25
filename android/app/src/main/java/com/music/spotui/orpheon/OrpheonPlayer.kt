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
package com.music.spotui.orpheon

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.CatalogReads
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.widget.WidgetCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Playback control and Spotify item opening on behalf of Orpheon extensions: the
 * `myspoti.player.play/pause/next/previous/seek` calls (the `playback.control` action) and the
 * taps on block items, cards and images that name a `spotify:` uri.
 */
object OrpheonPlayer {
    private const val TAG = "OrpheonPlayer"
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Carries out one `myspoti.player` command. Returns false for an unknown command. */
    fun control(context: Context, command: String, positionMs: Long): Boolean {
        val app = context.applicationContext
        when (command) {
            "play" -> main.post { SongPlayer.play() }
            "pause" -> main.post { SongPlayer.pause() }
            "seek" -> main.post { SongPlayer.seekTo(positionMs.coerceAtLeast(0)) }
            "next" -> session(app, WidgetCommands.args(WidgetCommands.NEXT))
            "previous" -> session(app, WidgetCommands.args(WidgetCommands.PREVIOUS))
            else -> return false
        }
        return true
    }

    private fun session(context: Context, args: android.os.Bundle) {
        main.post {
            if (!WidgetCommands.runInProcess(args)) WidgetCommands.viaSession(context, args)
        }
    }

    /**
     * Plays the songs [trackIds] (Spotify track ids) as a new list, starting with the one at
     * [index]. Songs are looked up in the catalog first; ones that cannot be found are left out.
     */
    fun playTracks(context: Context, trackIds: List<String>, index: Int) {
        val app = context.applicationContext
        val ids = trackIds.filter { it.isNotBlank() }.distinct().take(50)
        if (ids.isEmpty()) return
        val target = trackIds.getOrNull(index)
        scope.launch {
            val songs = withContext(Dispatchers.IO) { CatalogReads.songs(ids) }
            if (songs.isEmpty()) {
                Log.i(TAG, "none of ${ids.size} tapped songs could be found")
                return@launch
            }
            start(app, songs, songs.indexOfFirst { it.spotifyTrackId == target }.coerceAtLeast(0))
        }
    }

    /** Replaces the queue with [songs] and plays the one at [index]. Runs on the main thread. */
    private fun start(app: Context, songs: List<SongsModel>, index: Int) {
        val state = SongPlayer.currentState() ?: run {
            Log.i(TAG, "playback is not ready; the tapped song is not started")
            return
        }
        val song = songs[index]
        state.replaceQueueByUser(songs)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, app)
    }

    /**
     * Opens a catalog item ([OrpheonCatalogIds]) after finding it in the Spotify catalog: a song
     * plays with the other songs of its block ([siblings]), a Deezer playlist plays its songs, an
     * album or artist opens its page.
     */
    private fun openCatalogItem(
        context: Context,
        navController: NavController?,
        item: OrpheonCatalogIds.Hint,
        siblings: List<OrpheonCatalogIds.Hint>,
    ) {
        val app = context.applicationContext
        val ref = OrpheonCatalogIds.parse(item.uri) ?: return
        scope.launch {
            when (ref.kind) {
                "track" -> {
                    val list = siblings.filter { OrpheonCatalogIds.isCatalogTrack(it.uri) }
                        .let { all -> if (all.any { it.uri == item.uri }) all else listOf(item) }
                    val tapped = list.indexOfFirst { it.uri == item.uri }
                    val matches = OrpheonCatalogIds.songs(app, list)
                    if (matches.isEmpty()) return@launch notFound(app)
                    val index = matches.indexOfFirst { it.index == tapped }.takeIf { it >= 0 } ?: 0
                    start(app, matches.map { it.song }, index)
                }
                "playlist" -> {
                    val songs = OrpheonCatalogIds.playlistSongs(app, item)
                    if (songs.isEmpty()) return@launch notFound(app)
                    start(app, songs, 0)
                }
                "album" -> {
                    val page = OrpheonCatalogIds.album(item) ?: return@launch notFound(app)
                    navController?.navigate(albumRoute(page.name, page.artist, page.releaseDate, page.id))
                }
                "artist" -> {
                    val page = OrpheonCatalogIds.artist(item) ?: return@launch notFound(app)
                    navController?.navigate(artistRoute(page.name, page.id))
                }
            }
        }
    }

    private fun notFound(app: Context) {
        Log.i(TAG, "a tapped catalog item has no Spotify match")
        com.music.spotui.update.AppNotice.show(app, "Not found in the catalog")
    }

    /**
     * Opens what [uri] names: a song plays (with the other songs of its block, [siblings]), an
     * album, playlist, artist or show opens its page, an episode opens its show. A catalog item
     * of another provider is found in the Spotify catalog first ([openCatalogItem]); [subtitle] is
     * used for that search when the provider's record cannot be read.
     */
    fun open(
        context: Context,
        navController: NavController?,
        uri: String,
        title: String,
        subtitle: String? = null,
        siblings: List<OrpheonBlock.Item> = emptyList(),
    ) {
        if (OrpheonCatalogIds.isCatalogUri(uri)) {
            val hints = siblings.map { OrpheonCatalogIds.Hint(it.uri, it.title, it.subtitle) }
            openCatalogItem(context, navController, OrpheonCatalogIds.Hint(uri, title, subtitle), hints)
            return
        }
        val parts = uri.split(':')
        if (parts.size != 3 || parts[0] != "spotify") return
        val id = parts[2]
        when (parts[1]) {
            "track" -> {
                val ids = siblings.mapNotNull { s -> s.uri.split(':').takeIf { p -> p.size == 3 && p[0] == "spotify" && p[1] == "track" }?.get(2) }
                val list = if (id in ids) ids else listOf(id)
                playTracks(context, list, list.indexOf(id))
            }
            "playlist" -> navController?.navigate(playlistRoute(id, title))
            "artist" -> navController?.navigate(artistRoute(title, id))
            "show" -> navController?.navigate(showRoute(id, title))
            "album" -> scope.launch {
                val album = withContext(Dispatchers.IO) { Spotify.album(id).getOrNull() }
                val name = album?.name ?: title
                val artist = album?.artists?.firstOrNull()?.name.orEmpty()
                if (name.isNotBlank()) navController?.navigate(albumRoute(name, artist, album?.releaseDate.orEmpty(), id))
            }
            "episode" -> scope.launch {
                val episode = withContext(Dispatchers.IO) { Spotify.episodeDetails(id).getOrNull() }
                if (episode != null && episode.showId.isNotBlank()) {
                    navController?.navigate(showRoute(episode.showId, episode.showName))
                }
            }
        }
    }
}
