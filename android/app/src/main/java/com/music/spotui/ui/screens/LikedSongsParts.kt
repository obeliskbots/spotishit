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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.liked.LikedFilter
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.KeptDownloadSync
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.create.NamePlaylistScreen
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.RefreshCatalogOnConnectionChange

/** Liked Songs as its page shows them. */
internal class ShownLikedSongs(
    /** Every liked song, in the chosen order. */
    val all: List<SongsModel>,
    /** Those that the page works with: all of them, or the songs of the chosen genre. */
    val songs: List<SongsModel>,
    /** Null for the moment in which a genre chosen earlier is read. */
    val filter: LikedFilter.State?,
    /** The rows shown are the first ones only. */
    val arriving: Boolean,
) {
    val genre: Filter? get() = filter?.chosen
}

/** Loads Liked Songs when the page opens and when the connection returns, and what goes with them; [filtering] says that the genres are open. */
@Composable
internal fun KeepLikedSongsRead(model: LikedSongsViewModel, liked: ShownLikedSongs, filtering: Boolean) {
    val context = LocalContext.current
    val all = liked.all
    LaunchedEffect(model) {
        model.refresh()
    }
    RefreshCatalogOnConnectionChange(model::refresh)
    LaunchedEffect(all) {
        if (all.isNotEmpty()) {
            SongPlayer.prefetchSongs(all, context, contextId = "liked")
        }
    }
    LaunchedEffect(all.isNotEmpty()) {
        if (all.isNotEmpty()) model.filter.refresh()
    }
    // The songs' tags are only read for a listener who uses the filter.
    LaunchedEffect(all, filtering, liked.genre) {
        if (all.isNotEmpty() && (filtering || liked.genre != null)) model.filter.look(all)
    }
}

/** Hands the liked songs to their downloads as they arrive. */
@Composable
internal fun KeepLikedDownloadsFollowing(liked: ShownLikedSongs, savedIds: Set<Int>?) {
    val context = LocalContext.current
    val all = liked.all
    // A sheet that was opened while the first rows were there gets the others as they come.
    LaunchedEffect(all, liked.arriving) {
        DownloadPanel.follow(KeptDownloads.LIKED, KeptDownloads.LIKED_ID, all, whole = !liked.arriving)
    }
    // Liked Songs kept downloaded fetches songs liked since the last check when it is opened.
    LaunchedEffect(all, savedIds) {
        KeptDownloadSync.onListShown(context, KeptDownloads.LIKED, KeptDownloads.LIKED_ID, all, savedIds)
    }
}

/** Shows in [mode] what shuffle does now, also after it was changed elsewhere. */
@Composable
internal fun FollowShuffle(player: PlayerViewModel, mode: MutableState<SpotifyShuffleMode>) {
    val shuffled = player.shuffleState.value
    LaunchedEffect(shuffled) {
        mode.value = SpotifyWebPlayer.displayedSpotifyShuffleMode
            .takeUnless { it == SpotifyShuffleMode.UNKNOWN }
            ?: if (shuffled) SpotifyShuffleMode.SHUFFLE else SpotifyShuffleMode.OFF
    }
}

/** What the buttons, rows and menus of Liked Songs do. The page tells it what it [shows], as a playlist page does. */
internal class LikedSongsActions(
    private val context: Context,
    private val model: LikedSongsViewModel,
    private val player: PlayerViewModel,
) {
    private lateinit var liked: ShownLikedSongs
    private var savedIds: Set<Int>? = null

    fun shows(liked: ShownLikedSongs, savedIds: Set<Int>?) {
        this.liked = liked
        this.savedIds = savedIds
    }

    /**
     * The header play control. A current track that is playing pauses. A current track
     * that is paused resumes. Otherwise the full list replaces the queue and playback
     * starts from its first track, as the shipped build does.
     */
    fun play() {
        val songs = liked.songs
        val current = songs.any { it.id == model.currentSongId.value }
        val playing = model.currentSongPlayingState.value
        if (current) {
            model.continueList(songs)
        }
        if (current && playing) {
            model.setPlaying(false)
        } else if (current) {
            model.setPlaying(true)
        } else if (songs.isNotEmpty()) {
            // The first song, or a random playable one while shuffle is on.
            val first = PlaybackTransitionGuard.startIndex(songs, PlaybackTransitionGuard.skipUnavailable()).coerceAtLeast(0)
            model.updateQueue(songs)
            start(songs[first], first)
        }
    }

    /** Plays row [index] of the rows [shown]. */
    fun playRow(shown: List<SongsModel>, index: Int) {
        model.updateQueue(shown)
        start(shown[index], index)
    }

    private fun start(song: SongsModel, index: Int) {
        model.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "Liked Songs")
        SongPlayer.playChosen(song.url, context)
        NativePrefetch.row(song)
    }

    fun queue(song: SongsModel) = player.addToQueue(song)

    fun queueAll(songs: List<SongsModel>) = player.addAllToQueue(songs)

    /** Downloads every liked song, whatever genre is chosen. */
    fun download() = DownloadPanel.show(
        context, liked.all, savedIds,
        KeptDownloads.LIKED, KeptDownloads.LIKED_ID, "Liked Songs", "", whole = !liked.arriving,
    )

    /**
     * Removing from Liked Songs unlikes the songs; each heart changes at once and the
     * change is stored and sent by the like queue.
     */
    fun unlike(songs: List<SongsModel>) = songs.forEach { SpotifySync.setLiked(context, it.id, it.spotifyTrackId, false) }
}

/** How the listener looks at Liked Songs now: what they search for, checked and opened. */
@Stable
internal class LikedSongsView(val query: MutableState<String>, sorting: MutableState<Boolean>, filtering: MutableState<Boolean>, val selection: SongSelection) {
    var sorting by sorting

    /** The genres are open. */
    var filtering by filtering
        private set

    /** The song whose menu is open. */
    var menuSong by mutableStateOf<SongsModel?>(null)

    /** The songs offered to the Add to playlist sheet. */
    var adding by mutableStateOf<List<SongsModel>?>(null)

    /** A playlist of the chosen genre is being named. */
    var naming by mutableStateOf(false)

    // Filter and Select end each other.
    fun filter() {
        filtering = !filtering
        selection.end()
    }

    fun select() {
        filtering = false
        selection.switch()
    }

    fun filterDone() {
        filtering = false
    }
}

@Composable
internal fun rememberLikedSongsView(): LikedSongsView {
    val query = rememberSaveable { mutableStateOf("") }
    val sorting = rememberSaveable { mutableStateOf(false) }
    val filtering = rememberSaveable { mutableStateOf(false) }
    // Select mode, as on playlists: rows show check boxes, and the checked songs can be added to
    // a playlist, queued or removed from Liked Songs.
    val selection = rememberSongSelection(LIKED_SORT_ID)
    return remember(selection) { LikedSongsView(query, sorting, filtering, selection) }
}

/** The tool chips under the header, as in the official app. */
internal fun likedSongsTools(liked: ShownLikedSongs, view: LikedSongsView, sort: PlaylistSort): List<PlaylistTool> = buildList {
    val genre = liked.genre
    add(PlaylistTool(Lang.t("Add"), PlaylistGlyphs.Plus) { PlaylistEdit.openAddToLiked(liked.all.map { it.spotifyTrackId }) })
    if (liked.filter?.filters?.isNotEmpty() == true) {
        // Once the list of genres is closed, the chip names the chosen one.
        val picked = genre != null && !view.filtering
        add(
            PlaylistTool(
                label = if (picked) genre.title else Lang.t("Filter"),
                icon = MenuGlyphs.Sliders,
                on = view.filtering,
                picked = picked,
                onClick = view::filter,
            ),
        )
    }
    if (genre != null && liked.songs.isNotEmpty()) {
        add(PlaylistTool(Lang.t("Make this a playlist"), MenuGlyphs.Notes) { view.naming = true })
    }
    add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { view.sorting = true })
    if (liked.songs.isNotEmpty()) {
        add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = view.selection.on, onClick = view::select))
    }
}

/** The pages and sheets that Liked Songs opens over itself. */
@Composable
internal fun OpenLikedSongsSheets(liked: ShownLikedSongs, view: LikedSongsView) {
    val context = LocalContext.current
    if (view.naming) {
        NamePlaylistScreen(
            initial = liked.genre?.title.orEmpty(),
            onCreated = { id, name ->
                view.naming = false
                PlaylistPicker.fillNew(context, liked.songs, id, name)
            },
            onDismiss = { view.naming = false },
        )
    }
    view.adding?.let { chosen ->
        AddToPlaylistSheet(
            songs = chosen,
            fromId = null,
            fromRows = emptyList(),
            onDismiss = {
                view.adding = null
                view.selection.end()
            },
        )
    }
}

/** What can be done with the checked songs. */
@Composable
internal fun LikedSelectionBar(shown: List<SongsModel>, view: LikedSongsView, actions: LikedSongsActions, modifier: Modifier) {
    val selection = view.selection
    PlaylistSelectionBar(
        visible = selection.hasSongs,
        canRemove = true,
        onClose = { selection.end() },
        onAddToPlaylist = { view.adding = selection.chosen(shown).filter { it.spotifyTrackId.isNotBlank() } },
        onAddToQueue = {
            actions.queueAll(selection.chosen(shown))
            selection.end()
        },
        onRemove = {
            val chosen = selection.chosen(shown)
            selection.end()
            actions.unlike(chosen)
        },
        modifier = modifier,
    )
}

/** The Add songs page's target for Liked Songs holding [songs]. */
internal fun likedAddTarget(songs: List<SongsModel>) = PlaylistEdit.Target(
    id = PlaylistEdit.LIKED_TARGET,
    name = Lang.t("Liked Songs"),
    description = "",
    cover = "",
    trackIds = songs.map { it.spotifyTrackId },
)

/** The key Liked Songs' sort choice is stored under in [PlaylistSortStore]. */
internal const val LIKED_SORT_ID = "liked-songs"
