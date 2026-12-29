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

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.liked.LikedFilter
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.drive.rememberDriveList
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.CatalogUnavailable
import kotlinx.coroutines.delay

/**
 * Liked Songs page. A hero header carries the title, the count, the download, the
 * shuffle-mode menu and the play control. An optional search row filters the list
 * by title or artist and sorts it by any of the playlist sort orders. The Filter chip
 * lists only the songs of one genre or mood ([LikedFilter]); the header, the play control
 * and the queue then work with those songs, while the download covers every liked song.
 *
 * The playback queue holds the full list. The rows show the part that matches the search.
 * Long-press or the dots control opens [SongOptionsSheet].
 * Swiping a row adds the track to the queue, and the swipe's second action restarts
 * the track from the full list.
 *
 * The page background and the corner shapes go through [LookUi]. Track titles use
 * [BeatReactiveTrackTitle], and each track shown is offered to [NativePrefetch.row].
 */
@Composable
fun LikedSongsScreen(navController: NavController) {
    val model: LikedSongsViewModel = hiltViewModel()
    val player: PlayerViewModel = hiltViewModel()
    val openedAt = remember(model) {
        val now = SystemClock.elapsedRealtime()
        model.prepareLikedSongs()
        now
    }
    val response by model.songs.collectAsState()
    val context = LocalContext.current

    // Liked Songs keeps its sort choice like any playlist (PlaylistSortStore). The whole page
    // works with the list in the chosen order, so the play button starts at the first row shown.
    val sortKey = rememberSaveable { mutableStateOf(PlaylistSortStore.load(context, LIKED_SORT_ID).key()) }
    val sort = PlaylistSort.fromKey(sortKey.value)
    val liked = rememberShownLikedSongs(model, (response as? Response.Success)?.data.orEmpty(), sort)
    val songs = liked.songs
    val view = rememberLikedSongsView()
    LaunchedEffect(songs.isNotEmpty()) {
        if (songs.isNotEmpty()) {
            val elapsed = (SystemClock.elapsedRealtime() - openedAt).coerceAtLeast(0L)
            Log.i("SpotishitCache", "LikedSongsScreen rows visible: count=${songs.size} openToRowsMs=$elapsed")
        }
    }
    KeepLikedSongsRead(model, liked, view.filtering)

    // A confirmed unlike refreshes this list (see SpotifySync.setLiked), so the sheet only has to close here.
    view.menuSong?.let { song ->
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { view.menuSong = null })
    }
    val shuffleMode = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    FollowShuffle(player, shuffleMode)
    val savedIds = rememberDownloadedTrackIds(liked.all)
    val offlineUnavailable = rememberOfflineUnavailableTrackIdsState(liked.all, savedIds)

    // The visible rows: those that match the search. The queue and the download check use the full list.
    val list = rememberFilteredRows(songs, "${sort.key()}/${liked.genre?.tag.orEmpty()}", view.query.value)
    // Liked Songs loads in pages of 50. When playback was started from the rows loaded so far,
    // the rows that arrive later join the queue (mixed into the songs still to come while
    // shuffle is on), so the whole list plays instead of its first pages. The header plays the
    // full list and a row plays the shown one, so both are offered.
    LaunchedEffect(songs, list.songs) {
        if (songs.isNotEmpty() && !model.followLoadedRows(songs)) model.followLoadedRows(list.songs)
    }
    if (view.sorting) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                view.sorting = sortSheetStays(sort, it)
                sortKey.value = it.key()
                PlaylistSortStore.save(context, LIKED_SORT_ID, it)
            },
            onDismiss = { view.sorting = false },
        )
    }
    val listState = PlaybackPlaylistTop.rememberListState("liked-songs")
    // The find row opens above the header when the list is pulled down at its top, as on playlists.
    val findReveal = rememberFindBarReveal(listState, view.query)
    KeepLikedDownloadsFollowing(liked, savedIds)
    // The Add to Liked Songs page's first lists are read a moment after the page has settled.
    LaunchedEffect(liked.all.size) {
        if (liked.all.isEmpty()) return@LaunchedEffect
        delay(2_000L)
        PlaylistEdit.readAddListsAhead(context, likedAddTarget(liked.all))
    }
    val actions = remember { LikedSongsActions(context, model, player) }
    actions.shows(liked, savedIds)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        when {
            response is Response.Loading || liked.filter == null -> Loader()
            response is Response.Error -> CatalogUnavailable("Couldn't load liked songs", Modifier.fillMaxSize(), model::refresh)
            else -> LikedSongsPage(model, liked, list, view, actions, sort, shuffleMode, savedIds, offlineUnavailable, listState, findReveal, onBack = { navController.navigateUp() })
        }
    }
    OpenLikedSongsSheets(liked, view)
}

/** The liked songs that [read] holds, in the order [sort] and with the genre the listener chose. */
@Composable
private fun rememberShownLikedSongs(model: LikedSongsViewModel, read: List<SongsModel>, sort: PlaylistSort): ShownLikedSongs {
    val all = remember(read, sort) { sortPlaylistSongs(read, sort, newestFirst = true) }
    val filter by model.filter.state.collectAsState()
    val songs = remember(all, filter) { filter?.of(all) ?: emptyList() }
    val arriving by model.rowsArriving.collectAsState()
    return remember(all, songs, filter, arriving) { ShownLikedSongs(all, songs, filter, arriving) }
}

/** The page once the songs are there. */
@Composable
private fun LikedSongsPage(
    model: LikedSongsViewModel,
    liked: ShownLikedSongs,
    list: FilteredRows,
    view: LikedSongsView,
    actions: LikedSongsActions,
    sort: PlaylistSort,
    shuffleMode: MutableState<SpotifyShuffleMode>,
    savedIds: Set<Int>?,
    offlineUnavailable: State<Set<Int>>,
    listState: LazyListState,
    findReveal: FindBarReveal,
    onBack: () -> Unit,
) {
    val songs = liked.songs
    val query = view.query
    val downloaded = remember(liked.all, savedIds) { liked.all.isNotEmpty() && liked.all.all { savedIds?.contains(it.id) == true } }
    // Only the play controls read it, so the page itself does not run again when playback starts or pauses.
    val playing = remember(songs) {
        derivedStateOf { songs.any { it.id == model.currentSongId.value } && model.currentSongPlayingState.value }
    }
    val palette = remember { mutableStateOf(LikedLook.palette) }
    // The tool chips under the header and their pinned copy under the bar share one scroll position.
    val toolScroll = rememberScrollState()
    val tools = likedSongsTools(liked, view, sort)
    val collapse = rememberPlaylistCollapse(listState, "liked-header")
    PrefetchPlaylistRows(listState, list.songs, headerRows = 2)
    PreloadTrackRowArtwork(listState, list.songs, headerRows = 2)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = pagePadding(bottom = bottomChromeInset()),
        ) {
            PlaybackPlaylistUi.enter(query, null)
            playlistFindBarItem(reveal = findReveal, queryState = query, paletteState = palette, topColor = LikedLook.top)
            item(key = "liked-header") {
                LikedHeader(collapse, model, liked, actions, playing, shuffleMode, downloaded, tools, toolScroll)
            }
            if (list.songs.isEmpty() && query.value.isNotBlank()) {
                item(key = "no-results") {
                    Text(
                        text = Lang.format("No liked songs match ‘{}’", query.value),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(count = list.songs.size, key = { index -> list.keys[index] }) { index ->
                LikedSongRow(index, list, savedIds, offlineUnavailable, view, model, actions)
            }
        }
        PinnedToolChips(collapse, tools, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = Lang.t("Liked Songs"),
            palette = palette,
            playing = playing,
            onBack = onBack,
            onPlay = actions::play.takeUnless { songs.isEmpty() },
            barGradient = LikedLook.bar,
        )
        ListFastScroller(
            listState = listState,
            rows = list.songs.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
        LikedSelectionBar(list.songs, view, actions, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()))
        GenreFilterBar(
            visible = view.filtering,
            filters = liked.filter?.filters.orEmpty(),
            chosen = liked.genre,
            onChoose = model.filter::choose,
            onClose = view::filterDone,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()),
        )
    }
}

/** The colours of the Liked Songs header and its top bar, sampled from the official app's page. */
private val LikedLook = CollectionLook(Color(0xFF23337E), Color(0xFF223176), Color(0xFF1D2547))

/**
 * The header of Liked Songs ([CollectionHeader]): no cover, the blue gradient, the title and the
 * song count, the control row (download on the left, shuffle and play on the right) and the tool
 * chips (Add, Filter, Sort, Select).
 */
@Composable
private fun LikedHeader(
    collapse: PlaylistCollapse,
    model: LikedSongsViewModel,
    liked: ShownLikedSongs,
    actions: LikedSongsActions,
    playing: State<Boolean>,
    shuffleMode: MutableState<SpotifyShuffleMode>,
    downloaded: Boolean,
    tools: List<PlaylistTool>,
    toolScroll: ScrollState,
) {
    val response by model.songs.collectAsState()
    val songs = liked.songs
    CollectionHeader(
        collapse = collapse,
        title = Lang.t("Liked Songs"),
        countText = likedCountLabel(songs.size, response),
        look = LikedLook,
        tools = tools,
        toolScroll = toolScroll,
        onCountClick = { model.refresh() },
    ) {
        if (songs.isNotEmpty()) {
            PlaylistControlRow(
                songs = songs,
                downloaded = downloaded,
                playing = playing.value,
                shuffleMode = shuffleMode.value,
                onShuffleModeChange = {
                    // The shipped handler stores the mode and returns here. The playback branch
                    // that follows in the shipped bytecode is unreachable and is not ported.
                    SpotifyWebPlayer.setSpotifyShuffleMode(it)
                    shuffleMode.value = it
                },
                onDownload = actions::download,
                onShare = {},
                onPlay = actions::play,
                collapse = collapse,
                downloadDescription = Lang.t("Download liked songs"),
                // The songs of a genre are a list of their own, to which the rest of Liked Songs does not belong.
                drive = rememberDriveList(songs, "Liked Songs", kind = KeptDownloads.LIKED, id = KeptDownloads.LIKED_ID, whole = liked.genre != null || !liked.arriving),
                showShare = false,
            )
        } else {
            Spacer(Modifier.height(48.dp))
        }
    }
}

/** One liked track. A tap plays the list as it is shown, from this song on. */
@Composable
private fun LazyItemScope.LikedSongRow(
    index: Int,
    list: FilteredRows,
    savedIds: Set<Int>?,
    offlineUnavailable: State<Set<Int>>,
    view: LikedSongsView,
    model: LikedSongsViewModel,
    actions: LikedSongsActions,
) {
    val song = list.songs[index]
    val selection = view.selection
    Box(trackRowMotion(list.glide).then(selection.card(list.songs, index))) {
        TrackListRow(
            index = index,
            song = song,
            isDownloaded = savedIds?.contains(song.id) == true,
            offlineUnavailable = song.id in offlineUnavailable.value,
            isCurrent = song.id == model.currentSongId.value,
            playing = model.currentSongPlayingState.value,
            onPlay = { actions.playRow(list.songs, index) },
            onQueue = { actions.queue(song) },
            onMenu = { view.menuSong = song },
            selected = selection.mark(song),
            selectReveal = selection::reveal,
            onSelect = { selection.toggle(song) },
        )
    }
}

/**
 * The count line under the Liked Songs title: a loading or retry note while the list is
 * empty and still loading or failed, otherwise the number of songs.
 */
private fun likedCountLabel(count: Int, response: Response<*>?): String = when {
    count == 0 && response is Response.Error ->
        Lang.t("Couldn't load liked songs") + " \u00b7 " + Lang.t("Tap to retry")
    count == 0 && (response == null || response is Response.Loading) -> Lang.t("Loading your liked songs…")
    else -> Lang.format(if (count == 1) "{} song" else "{} songs", count)
}
