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
import android.net.Uri
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the buttons, chips, rows and menus of a playlist page do. The page keeps one of these and tells it what
 * it shows now ([shows]), so a row does not run again because something else of the playlist arrived.
 */
internal class PlaylistActions(
    private val context: Context,
    private val navController: NavController,
    private val scope: CoroutineScope,
    private val model: PlaylistViewModel,
    private val player: PlayerViewModel,
) {
    private lateinit var playlist: ShownPlaylist
    private lateinit var rights: PlaylistRights
    private var savedIds: Set<Int>? = null
    private var skipUnavailable = false

    fun shows(playlist: ShownPlaylist, rights: PlaylistRights, savedIds: Set<Int>?, skipUnavailable: Boolean) {
        this.playlist = playlist
        this.rights = rights
        this.savedIds = savedIds
        this.skipUnavailable = skipUnavailable
    }

    /**
     * Starts or pauses the playlist. A current track updates the queue first. A playing
     * current track pauses, a paused current track resumes, and otherwise the full list
     * replaces the queue and playback starts from its first track.
     */
    fun play() {
        val songs = playlist.songs
        val current = songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) }
        val playing = current && model.currentSongPlayingState.value
        if (current) {
            model.continueList(songs)
        }
        if (playing) {
            model.setPlaying(false)
        } else if (current) {
            model.setPlaying(true)
        } else if (songs.isNotEmpty()) {
            model.updateQueue(songs)
            // Playback starts at the first row that can play, or at a random playable row while
            // shuffle is on. With no playable row, the first row is used and the failure path passes
            // over the rest of the list.
            val start = PlaybackTransitionGuard.startIndex(songs, skipUnavailable).coerceAtLeast(0)
            val first = songs[start]
            model.updateSongState(first.coverUri, first.title, first.singer, true, first.id, start, playlist.title)
            SongPlayer.playChosen(first.url, context)
            NativePrefetch.row(first)
        }
    }

    /** Plays row [index] of the rows [shown], or the next one that can play. */
    fun playRow(shown: List<SongsModel>, index: Int) {
        // Tracks with an address can still be played by a search provider.
        val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable) ?: return
        val picked = shown[target]
        model.updateQueue(shown)
        model.updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, target, playlist.details.name)
        SongPlayer.playChosen(picked.url, context)
        NativePrefetch.row(picked)
    }

    /** Plays [picked], one of the songs recommended under the playlist, and then the others of [list]. */
    fun playRecommended(picked: SongsModel, list: List<SongsModel>) {
        model.playRecommended(picked, list)
        SongPlayer.playChosen(picked.url, context)
    }

    fun queue(song: SongsModel) = player.addToQueue(song)

    fun queueAll(songs: List<SongsModel>) = player.addAllToQueue(songs)

    fun download() = DownloadPanel.show(
        context, playlist.songs, savedIds,
        KeptDownloads.PLAYLIST, playlist.id, playlist.title, playlist.storedCover, whole = playlist.rows.everyRow,
    )

    fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://open.spotify.com/playlist/${playlist.id}")
            putExtra(Intent.EXTRA_SUBJECT, playlist.title)
        }
        runCatching { context.startActivity(Intent.createChooser(send, Lang.t("Share"))) }
            .onFailure { AppNotice.error(Lang.t("No app can share this link")) }
    }

    /** Opens the previews of the songs; the playlist's own feed of them is only for its own order, [ordered]. */
    fun preview(ordered: Boolean) = PlaylistPreviews.open(
        navController,
        PlaylistPreviews.Request(
            playlist.title,
            playlist.songs,
            source = PlaylistPreviews.Source(SpotifyWatchFeed.PLAYLIST, playlist.id, ordered = ordered),
        ),
    )

    /** The playlist as the editing pages take it; [gone] is a song for which another copy is looked for. */
    fun target(gone: SongsModel? = null) = PlaylistEdit.Target(
        id = playlist.id,
        name = playlist.title,
        description = playlist.details.time,
        cover = playlist.details.coverUri,
        trackIds = PlaylistEdit.heldIds(playlist.songs),
        artwork = playlist.songs.asSequence().map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(12).toList(),
        kept = !rights.canAdd,
        gone = gone,
    )

    fun add() = PlaylistEdit.openAdd(target())

    fun reorder() = PlaylistEdit.openReorder(target(), playlist.rows.read)

    fun editDetails() = PlaylistEdit.openEdit(target())

    fun editCover() = PlaylistEdit.openCoverEditor(target())

    fun invite() {
        scope.launch { PlaylistEdit.invite(context, playlist.id, playlist.title) }
    }

    fun remove(songs: List<SongsModel>) = PlaylistEdit.removeRows(context, playlist.id, songs, playlist.rows.read)

    fun delete() = PlaylistEdit.finish { PlaylistEdit.delete(context, playlist.id) }

    /** Adds the playlist to the listener's library, or takes it out. */
    fun setInLibrary(there: Boolean) = PlaylistEdit.finish {
        PlaylistEdit.setInLibrary(context, playlist.id, playlist.title, playlist.storedCover, playlist.details.artists, there)
    }

    fun setPublic(public: Boolean) = PlaylistEdit.finish {
        if (PlaylistEdit.setPublic(context, playlist.id, public)) {
            rights.changed(if (public) PlaylistVisibility.PUBLIC else PlaylistVisibility.PRIVATE)
        }
    }

    /**
     * Opens a description link. Playlist links navigate inside the app; other links are
     * handed to the system, and a failure shows a short message.
     */
    fun openLink(url: String, label: String) {
        val linked = spotifyPlaylistIdFromLink(url)
        if (linked != null) {
            navController.navigate(playlistRoute(linked, label.trim()))
            return
        }
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
        if (opened.isFailure) {
            Lang.toast(context, "Unable to open this link", 0).show()
        }
    }

    fun openPlaylist(id: String, name: String) = navController.navigate(playlistRoute(id, name))

    fun back() {
        navController.navigateUp()
    }
}

/** The tool chips under the header: what the listener may change, the order of the list and Select mode. */
internal fun playlistTools(
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    actions: PlaylistActions,
    sort: PlaylistSort,
    selection: SongSelection,
    onSort: () -> Unit,
): List<PlaylistTool> = buildList {
    if (!playlist.weekly && (rights.canAdd || rights.keepsHere)) add(PlaylistTool(Lang.t("Add"), PlaylistGlyphs.Plus, onClick = actions::add))
    if (!playlist.weekly && rights.canEdit) {
        if (playlist.songs.isNotEmpty()) add(PlaylistTool(Lang.t("Edit"), PlaylistGlyphs.Lines, onClick = actions::reorder))
        add(PlaylistTool(Lang.t("Name & details"), PlaylistGlyphs.Pencil, onClick = actions::editDetails))
    }
    add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort, onClick = onSort))
    if (playlist.songs.isNotEmpty()) {
        add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selection.on) { selection.switch() })
    }
}
