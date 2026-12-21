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

import com.music.spotui.update.AppNotice
import com.music.spotui.data.api.SpotifySync
import androidx.compose.foundation.rememberScrollState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.derivedStateOf
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SavedInTrackControl
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel

/**
 * Liked Songs page. A hero header carries the title, the count, the download, the
 * shuffle-mode menu and the play control. An optional search row filters the list
 * by title or artist and sorts it by any of the playlist sort orders.
 *
 * The playback queue always holds the full liked list. The rows show the filtered
 * view. Long-press or the dots control opens [SongOptionsSheet].
 * Swiping a row adds the track to the queue, and the swipe's second action restarts
 * the track from the full list.
 *
 * The page background and the corner shapes go through [LookUi]. Track titles use
 * [BeatReactiveTrackTitle], and each track shown is offered to [NativePrefetch.row].
 */
@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LikedSongsScreen(navController: NavController) {
    val likedSongsViewModel: LikedSongsViewModel = hiltViewModel()
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val openStartMs = remember(likedSongsViewModel) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        likedSongsViewModel.prepareLikedSongs()
        t0
    }
    val songsResponse by likedSongsViewModel.songs.collectAsState()
    val context = LocalContext.current

    val songs: List<SongsModel> = (songsResponse as? Response.Success)?.data.orEmpty()
    LaunchedEffect(songs.isNotEmpty()) {
        if (songs.isNotEmpty()) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - openStartMs).coerceAtLeast(0L)
            android.util.Log.i("SpotishitCache", "LikedSongsScreen rows visible: count=${songs.size} openToRowsMs=$elapsed")
        }
    }

    LaunchedEffect(likedSongsViewModel) {
        likedSongsViewModel.refresh()
    }
    RefreshCatalogOnConnectionChange(likedSongsViewModel::refresh)
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, contextId = "liked")
        }
    }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            // A confirmed unlike refreshes this list (see SpotifySync.setLiked), so the
            // sheet only has to close here.
            onDismiss = { menuSong = null },
        )
    }

    // The page state is held in MutableState objects so the header and the list helpers can
    // read and write the same holders.
    val queryState = rememberSaveable { mutableStateOf("") }
    // Liked Songs keeps its sort choice like any playlist (PlaylistSortStore).
    val sortKeyState = rememberSaveable { mutableStateOf(PlaylistSortStore.load(context, LIKED_SORT_ID).key()) }
    var sortSheetOpen by rememberSaveable { mutableStateOf(false) }
    val shuffleState = remember {
        mutableStateOf(
            SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN }
                ?: SpotifyShuffleMode.OFF
        )
    }
    val savedIds = rememberDownloadedTrackIds(songs)
    val offlineUnavailableState = rememberOfflineUnavailableTrackIdsState(songs, savedIds)
    val likedDownloadedState = remember(songs, savedIds) {
        mutableStateOf(songs.isNotEmpty() && songs.all { savedIds?.contains(it.id) == true })
    }
    val query = queryState.value
    val sort = PlaylistSort.fromKey(sortKeyState.value)

    // The visible rows: the query filter first, then the chosen sort.
    // The queue and the download check always use the full list.
    val shown: List<SongsModel> = remember(songs, query, sort) {
        val filtered = if (query.isBlank()) {
            songs
        } else {
            songs.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.singer.contains(query, ignoreCase = true)
            }
        }
        sortPlaylistSongs(filtered, sort)
    }
    // Liked Songs loads in pages of 50. When playback was started from the rows loaded so far,
    // the rows that arrive later join the queue (mixed into the songs still to come while
    // shuffle is on), so the whole list plays instead of its first pages. The header plays the
    // full list and a row plays the shown one, so both are offered.
    LaunchedEffect(songs, shown) {
        if (songs.isNotEmpty() && !likedSongsViewModel.followLoadedRows(songs)) likedSongsViewModel.followLoadedRows(shown)
    }
    if (sortSheetOpen) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sortKeyState.value = it.key()
                PlaylistSortStore.save(context, LIKED_SORT_ID, it)
                sortSheetOpen = false
            },
            onDismiss = { sortSheetOpen = false },
        )
    }

    // Saved with the screen, so a main screen created again from saved state keeps the position.
    val createdState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val listState: LazyListState =
        PlaybackPlaylistTop.state(createdState, currentComposer, "liked-songs") as LazyListState
    // The find row opens above the header when the list is pulled down at its top, as on
    // playlists.
    val findReveal = rememberFindBarReveal(listState, queryState)
    val paletteState = remember { mutableStateOf(LikedLook.palette) }

    val downloadAction: () -> Unit = {
        DownloadPanel.show(
            context, songs, savedIds,
            com.music.spotui.downloads.KeptDownloads.LIKED, com.music.spotui.downloads.KeptDownloads.LIKED_ID, "Liked Songs", "",
        )
    }
    // Liked Songs kept downloaded fetches songs liked since the last check when it is opened.
    LaunchedEffect(songs, savedIds) {
        com.music.spotui.downloads.KeptDownloadSync.onListShown(
            context, com.music.spotui.downloads.KeptDownloads.LIKED, com.music.spotui.downloads.KeptDownloads.LIKED_ID, songs, savedIds,
        )
    }
    // The Add to Liked Songs page's first lists are read a moment after the page has settled.
    LaunchedEffect(songs.size) {
        if (songs.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000L)
        PlaylistEdit.readAddListsAhead(context, likedAddTarget(songs))
    }

    val onShuffleModeChange: (SpotifyShuffleMode) -> Unit = { mode ->
        // The shipped handler stores the mode and returns here. The playback branch
        // that follows in the shipped bytecode is unreachable and is not ported.
        SpotifyWebPlayer.setSpotifyShuffleMode(mode)
        shuffleState.value = mode
    }

    // Select mode, as on playlists: rows show check boxes, and the checked songs can be added to
    // a playlist, queued or removed from Liked Songs.
    var selecting by remember { mutableStateOf(false) }
    val checked = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val selectAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(selecting) {
        selectAnim.animateTo(
            if (selecting) 1f else 0f,
            androidx.compose.animation.core.tween(if (selecting) 180 else 140, easing = PageEase),
        )
    }
    val selectionShown by remember { derivedStateOf { selecting || selectAnim.value > 0f } }
    fun selectKey(song: SongsModel) = song.spotifyTrackId.ifBlank { song.id.toString() }
    fun endSelect() {
        selecting = false
        checked.clear()
    }
    val checkedSongs: () -> List<SongsModel> = { shown.filter { checked[selectKey(it)] == true } }
    BackHandler(enabled = selecting) { endSelect() }
    var choosingFor by remember { mutableStateOf<List<SongsModel>?>(null) }

    // The tool chips under the header, as in the official app; their pinned copy under the bar
    // shares one scroll position with them.
    val toolScroll = rememberScrollState()
    val tools = buildList {
        add(PlaylistTool(Lang.t("Add"), PlaylistGlyphs.Plus) { PlaylistEdit.openAddToLiked(songs.map { it.spotifyTrackId }) })
        add(
            PlaylistTool(
                label = if (sort.field == PlaylistSortField.CUSTOM) Lang.t("Sort") else sort.label(),
                icon = PlaylistGlyphs.Sort,
            ) { sortSheetOpen = true },
        )
        if (songs.isNotEmpty()) {
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selecting) {
                if (selecting) endSelect() else selecting = true
            })
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        if (songsResponse is Response.Loading) {
            Loader()
            return@Surface
        }
        if (songsResponse is Response.Error) {
            CatalogUnavailable("Couldn't load Liked Songs", Modifier.fillMaxSize(), likedSongsViewModel::refresh)
            return@Surface
        }

        // The top-row hold refers back to this screen; it is released when the screen leaves.
        DisposableEffect(listState) { onDispose { PlaybackPlaylistTop.release(listState) } }
        PlaybackPlaylistTop.hold(listState)
        val collapse = rememberPlaylistCollapse(listState, "liked-header")
        PrefetchPlaylistRows(listState, shown, headerRows = 2)
        PreloadTrackRowArtwork(listState, shown, headerRows = 2)
        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = PaddingValues(bottom = bottomChromeInset()),
        ) {
            PlaybackPlaylistUi.enter(queryState, null)
            playlistFindBarItem(
                reveal = findReveal,
                queryState = queryState,
                paletteState = paletteState,
                topColor = LikedLook.top,
            )
            item(key = "liked-header") {
                LikedHeader(
                    collapse = collapse,
                    likedSongsViewModel = likedSongsViewModel,
                    songs = songs,
                    context = context,
                    shuffleState = shuffleState,
                    likedDownloadedState = likedDownloadedState,
                    downloadAction = downloadAction,
                    onShuffleModeChange = onShuffleModeChange,
                    tools = tools,
                    toolScroll = toolScroll,
                )
            }
            if (shown.isEmpty() && query.isNotBlank()) {
                item(key = "no-results") {
                    Text(
                        text = "No liked songs match ‘$query’",
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(
                count = shown.size,
                key = { index -> playlistSongRowKey(index, shown[index]) },
            ) { index ->
                val song = shown[index]
                val rowChecked = if (selectionShown) checked[selectKey(song)] == true else null
                val cardModifier = if (rowChecked == true) {
                    val above = index > 0 && checked[selectKey(shown[index - 1])] == true
                    val below = index < shown.lastIndex && checked[selectKey(shown[index + 1])] == true
                    Modifier.checkedCard(above, below)
                } else {
                    Modifier
                }
                Box(cardModifier) {
                    LikedSongRow(
                        index = index,
                        song = song,
                        isDownloaded = savedIds?.contains(song.id) == true,
                        offlineUnavailable = song.id in offlineUnavailableState.value,
                        shownList = shown,
                        fullList = songs,
                        likedSongsViewModel = likedSongsViewModel,
                        playerViewModel = playerViewModel,
                        context = context,
                        onMenuSong = { menuSong = it },
                        selected = rowChecked,
                        selectReveal = { selectAnim.value },
                        onSelect = {
                            val key = selectKey(song)
                            if (checked[key] == true) checked.remove(key) else checked[key] = true
                        },
                    )
                }
            }
        }
        val current = songs.any { it.id == likedSongsViewModel.currentSongId.value }
        PinnedToolChips(collapse, tools, LikedLook.chip, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = "Liked Songs",
            palette = LikedLook.palette,
            playing = current && likedSongsViewModel.currentSongPlayingState.value,
            onBack = { navController.navigateUp() },
            onPlay = if (songs.isEmpty()) null else {
                {
                    playOrToggleLiked(
                        likedSongsViewModel,
                        songs,
                        songs.any { it.id == likedSongsViewModel.currentSongId.value },
                        likedSongsViewModel.currentSongPlayingState.value,
                        context,
                    )
                }
            },
            barGradient = LikedLook.bar,
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
        PlaylistSelectionBar(
            visible = selecting && checked.isNotEmpty(),
            color = LikedLook.chip,
            canRemove = true,
            onClose = { endSelect() },
            onAddToPlaylist = { choosingFor = checkedSongs().filter { it.spotifyTrackId.isNotBlank() } },
            onAddToQueue = {
                checkedSongs().forEach { playerViewModel.addToQueue(it) }
                endSelect()
            },
            onRemove = {
                // Removing from Liked Songs unlikes the songs; each heart changes at once and the
                // change is stored and sent by the like queue.
                val chosen = checkedSongs().filter { it.spotifyTrackId.isNotBlank() }
                endSelect()
                chosen.forEach { SpotifySync.setLiked(context, it.id, it.spotifyTrackId, false) }
                if (chosen.isNotEmpty()) {
                    AppNotice.success(
                        if (chosen.size == 1) Lang.t("Removed 1 song from Liked Songs")
                        else Lang.t("Removed {} songs from Liked Songs").replace("{}", chosen.size.toString()),
                    )
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()),
        )
        }
    }
    choosingFor?.let { chosen ->
        AddToPlaylistSheet(
            songs = chosen,
            fromId = null,
            fromRows = emptyList(),
            onDismiss = {
                choosingFor = null
                endSelect()
            },
        )
    }
}

/** The Add songs page's target for Liked Songs holding [songs]. */
private fun likedAddTarget(songs: List<SongsModel>) = PlaylistEdit.Target(
    id = PlaylistEdit.LIKED_TARGET,
    name = Lang.t("Liked Songs"),
    description = "",
    cover = "",
    trackIds = songs.map { it.spotifyTrackId },
)

/** The colours of the Liked Songs header, its top bar and its chips, sampled from the official app's page. */
private val LikedLook = CollectionLook(Color(0xFF23337E), Color(0xFF223176), Color(0xFF1D2547))

/**
 * The header of Liked Songs ([CollectionHeader]): no cover, the blue gradient, the title and the
 * song count, the control row (download on the left, shuffle and play on the right) and the tool
 * chips (Add, Sort, Select).
 */
@Composable
private fun LikedHeader(
    collapse: PlaylistCollapse,
    likedSongsViewModel: LikedSongsViewModel,
    songs: List<SongsModel>,
    context: Context,
    shuffleState: MutableState<SpotifyShuffleMode>,
    likedDownloadedState: MutableState<Boolean>,
    downloadAction: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    tools: List<PlaylistTool>,
    toolScroll: androidx.compose.foundation.ScrollState,
) {
    val response by likedSongsViewModel.songs.collectAsState()
    val playing = likedSongsViewModel.currentSongPlayingState.value
    val current = songs.any { it.id == likedSongsViewModel.currentSongId.value }
    CollectionHeader(
        collapse = collapse,
        title = "Liked Songs",
        countText = likedCountLabel(songs.size, response),
        look = LikedLook,
        tools = tools,
        toolScroll = toolScroll,
        onCountClick = { likedSongsViewModel.refresh() },
    ) {
        if (songs.isNotEmpty()) {
            PlaylistControlRow(
                songs = songs,
                downloaded = likedDownloadedState.value,
                playing = current && playing,
                shuffleMode = shuffleState.value,
                onShuffleModeChange = onShuffleModeChange,
                onDownload = downloadAction,
                onShare = {},
                onPlay = {
                    playOrToggleLiked(likedSongsViewModel, songs, current, playing, context)
                },
                collapse = collapse,
                downloadDescription = "Download liked songs",
                showShare = false,
            )
        } else {
            Spacer(Modifier.height(48.dp))
        }
    }
}

/**
 * One liked track row. The row is wrapped in [SwipeSongRow], whose two actions queue the
 * track or restart it from the full list. The row shows the cover, the playing-aware
 * title, the artist line and the dots menu.
 */
@Composable
private fun LikedSongRow(
    index: Int,
    song: SongsModel,
    isDownloaded: Boolean,
    offlineUnavailable: Boolean,
    shownList: List<SongsModel>,
    fullList: List<SongsModel>,
    likedSongsViewModel: LikedSongsViewModel,
    playerViewModel: PlayerViewModel,
    context: Context,
    onMenuSong: (SongsModel) -> Unit,
    selected: Boolean? = null,
    selectReveal: () -> Float = { 1f },
    onSelect: () -> Unit = {},
) {
    TrackListRow(
        index = index,
        song = song,
        isDownloaded = isDownloaded,
        offlineUnavailable = offlineUnavailable,
        isCurrent = song.id == likedSongsViewModel.currentSongId.value,
        playing = likedSongsViewModel.currentSongPlayingState.value,
        onPlay = {
            likedSongsViewModel.updateQueue(shownList)
            likedSongsViewModel.updateSongState(
                song.coverUri,
                song.title,
                song.singer,
                true,
                song.id,
                index,
                "Liked Songs",
            )
            SongPlayer.playSong(song.url, context)
            NativePrefetch.row(song)
        },
        onQueue = { playerViewModel.addToQueue(song) },
        onRestart = {
            val fullIndex = fullList.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: index
            likedSongsViewModel.updateQueue(fullList)
            likedSongsViewModel.updateSongState(
                song.coverUri,
                song.title,
                song.singer,
                true,
                song.id,
                fullIndex,
                "Liked Songs",
            )
            SongPlayer.playSong(song.url, context)
            NativePrefetch.row(song)
            Lang.toast(context, "Reloading Spotify \u2022 playing ${song.title}", 0).show()
        },
        onMenu = { onMenuSong(song) },
        selected = selected,
        selectReveal = selectReveal,
        onSelect = onSelect,
    )
}

/** Size of the cover in [TrackListRow]; [PreloadTrackRowArtwork] reads covers at this size. */
internal val TrackRowCoverSize = 52.dp

/**
 * Reads the covers of the [TrackListRow]s just past the edge of [listState]'s viewport into memory,
 * so covers already on disk are drawn as soon as their rows appear. [headerRows] is the number of
 * list items before the first song.
 */
@Composable
internal fun PreloadTrackRowArtwork(listState: LazyListState, songs: List<SongsModel>, headerRows: Int) {
    com.music.spotui.ui.components.PreloadListArtwork(listState, TrackRowCoverSize) { index ->
        songs.getOrNull(index - headerRows)?.coverUri
    }
}

/**
 * The track row shared by the Liked Songs and Playlist pages. It shows the cover, the
 * playing-aware title and the artist line, and the dots menu. Tapping the row calls [onPlay], long-press and the dots call [onMenu], and the
 * swipe actions call [onQueue] and [onRestart]. [showSavedIn] adds the heart control the
 * Playlist page shows before the dots; the Liked Songs page does not show it.
 *
 * [detail], when given, is a third line under the artists, such as a download's source and quality.
 * Rows of songs kept on the phone pass false for [prefetch], so they are not offered to the
 * visible-row prefetch, which prepares streams for songs that play from the network.
 *
 * In a page's Select mode [selected] is not null: a check box slides in before the cover as
 * [selectReveal] goes from 0 to 1 (read while laying out, so the slide recomposes nothing), and a
 * tap or a long press on the row calls [onSelect] instead of playing it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TrackListRow(
    index: Int,
    song: SongsModel,
    isCurrent: Boolean,
    playing: Boolean,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onRestart: () -> Unit,
    onMenu: () -> Unit,
    showSavedIn: Boolean = false,
    isDownloaded: Boolean,
    offlineUnavailable: Boolean = false,
    addedBy: com.music.spotui.playlistedit.AddedBy? = null,
    selected: Boolean? = null,
    selectReveal: () -> Float = { 1f },
    onSelect: () -> Unit = {},
    detail: androidx.compose.ui.text.AnnotatedString? = null,
    prefetch: Boolean = true,
) {
    if (prefetch) LaunchedEffect(song) { NativePrefetch.row(song) }

    SongSwipeRow(onQueue, onRestart) {
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                // Rows start 16 dp from the edge, in line with the page header above them.
                .padding(start = 16.dp, end = 20.dp, top = 7.dp, bottom = 7.dp)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onLongClick = if (selected != null) onSelect else onMenu,
                    onClick = if (selected != null) onSelect else onPlay,
                ),
        ) {
            if (selected != null) {
                // The box and the gap after it are 28 dp wide when fully shown; the slot grows from
                // nothing, so the cover and titles slide right as the box fades in.
                Box(
                    Modifier.layout { measurable, _ ->
                        val reveal = selectReveal().coerceIn(0f, 1f)
                        // A 16 dp box and a 16 dp gap: the cover moves from 16 dp to 48 dp.
                        val full = 32.dp.roundToPx()
                        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(full, 16.dp.roundToPx()))
                        layout((full * reveal).toInt(), placeable.height) {
                            placeable.placeWithLayer(0, 0) { alpha = reveal }
                        }
                    },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    SelectionBox(checked = selected)
                }
            }
            com.music.spotui.ui.components.ResilientArtworkImage(
                url = song.coverUri,
                compact = true,
                modifier = Modifier
                    .size(TrackRowCoverSize)
                    .clip(LookUi.round(5f))
                    .offlineUnavailableContent(offlineUnavailable),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 13.dp, end = 8.dp)
                    .offlineUnavailableContent(offlineUnavailable),
            ) {
                BeatReactiveTrackTitle(
                    text = song.title,
                    songId = song.id,
                    subtitle = song.spotifyTrackId,
                    isCurrent = isCurrent,
                    isPlaying = playing,
                    color = ZiroTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier,
                    playingColor = Color.Unspecified,
                    maxLines = 0,
                )
                Text(
                    text = song.singer,
                    modifier = Modifier.padding(top = 2.dp),
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Shared playlists name the person who added each song.
                if (addedBy != null) com.music.spotui.playlistedit.AddedByLine(addedBy)
                if (detail != null) {
                    Text(
                        text = detail,
                        modifier = Modifier.padding(top = 2.dp),
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        inlineContent = com.music.spotui.downloads.SourceLineMarks,
                    )
                }
            }
            // Queued, saving, just saved, failed, or saved earlier.
            com.music.spotui.ui.components.TrackDownloadMark(
                url = song.url,
                isDownloaded = isDownloaded,
                modifier = Modifier.padding(end = 4.dp),
            )
            if (showSavedIn) {
                SavedInTrackControl(song, LocalContext.current)
            }
            Icon(
                painter = painterResource(id = R.drawable.ic_dots),
                contentDescription = "Track options",
                tint = ZiroTextSecondary,
                modifier = Modifier
                    .size(44.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onMenu,
                    )
                    .padding(12.dp),
            )
        }
    }
}

/**
 * The header play control. A current track that is playing pauses. A current track
 * that is paused resumes. Otherwise the full list replaces the queue and playback
 * starts from its first track, as the shipped build does.
 */
private fun playOrToggleLiked(
    likedSongsViewModel: LikedSongsViewModel,
    songs: List<SongsModel>,
    current: Boolean,
    playing: Boolean,
    context: Context,
) {
    if (current) {
        likedSongsViewModel.updateQueue(songs)
    }
    if (current && playing) {
        likedSongsViewModel.setPlaying(false)
    } else if (current) {
        likedSongsViewModel.setPlaying(true)
    } else if (songs.isNotEmpty()) {
        // The first song, or a random playable one while shuffle is on.
        val start = PlaybackTransitionGuard.startIndex(songs, PlaybackTransitionGuard.skipUnavailable()).coerceAtLeast(0)
        val first = songs[start]
        likedSongsViewModel.updateQueue(songs)
        likedSongsViewModel.updateSongState(
            first.coverUri,
            first.title,
            first.singer,
            true,
            first.id,
            start,
            "Liked Songs",
        )
        SongPlayer.playSong(first.url, context)
        NativePrefetch.row(first)
    }
}

/** The key Liked Songs' sort choice is stored under in [PlaylistSortStore]. */
private const val LIKED_SORT_ID = "liked-songs"


/**
 * The count line under the Liked Songs title: a loading or retry note while the list is
 * empty and still loading or failed, otherwise the number of songs.
 */
private fun likedCountLabel(count: Int, response: Response<*>?): String = when {
    count == 0 && response is Response.Error -> "Couldn't load liked songs \u00b7 Tap to retry"
    count == 0 && (response == null || response is Response.Loading) -> "Loading your liked songs\u2026"
    else -> "$count " + if (count == 1) "song" else "songs"
}
