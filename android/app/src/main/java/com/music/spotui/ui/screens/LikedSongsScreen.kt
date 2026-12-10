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

import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.desk.Desk
import com.music.spotui.desk.DeskHero
import com.music.spotui.desk.DeskHover
import com.music.spotui.desk.DeskLiked
import com.music.spotui.desk.DeskPlaylistTools
import com.music.spotui.desk.DeskRows
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.PlaybackPlaylistBar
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
import com.music.spotui.ui.components.SpotifyShuffleModeMenu
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.util.Locale

/**
 * Liked Songs page. A hero header carries the title, the count, the download, the
 * shuffle-mode menu and the play control. An optional search row filters the list
 * by title or artist and can sort it alphabetically.
 *
 * The playback queue always holds the full liked list. The rows show the filtered
 * view over the Desk layout. Long-press or the dots control opens [SongOptionsSheet].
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

    // The page state is held in MutableState objects because the Desk helpers
    // read and write these holders directly.
    val showSearchState = rememberSaveable { mutableStateOf(false) }
    val queryState = rememberSaveable { mutableStateOf("") }
    val alphabeticalState = rememberSaveable { mutableStateOf(false) }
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
    val alphabetical = alphabeticalState.value

    // The visible rows: the query filter first, then the alphabetical sort when enabled.
    // The queue and the download check always use the full list.
    val shown: List<SongsModel> = remember(songs, query, alphabetical) {
        val filtered = if (query.isBlank()) {
            songs
        } else {
            songs.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.singer.contains(query, ignoreCase = true)
            }
        }
        if (alphabetical) {
            filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
        } else {
            filtered
        }
    }

    // The search row reveals while the list scrolls down and hides on the way back up.
    // The reveal flag goes through Desk.stickySearch, as in the shipped page.
    val createdState = remember { LazyListState() }
    val listState: LazyListState =
        PlaybackPlaylistTop.state(createdState, currentComposer, "liked-songs") as LazyListState
    val revealSearch = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y <= 10f || listState.firstVisibleItemIndex != 0) {
                        if (available.y < -10f && Desk.stickySearch(showSearchState.value)) {
                            showSearchState.value = Desk.stickySearch(false)
                        }
                    } else {
                        showSearchState.value = Desk.stickySearch(true)
                    }
                }
                return Offset.Zero
            }
        }
    }

    val downloadAction: () -> Unit = {
        DownloadPanel.show(context, songs, savedIds)
    }

    val onShuffleModeChange: (SpotifyShuffleMode) -> Unit = { mode ->
        // The shipped handler stores the mode and returns here. The playback branch
        // that follows in the shipped bytecode is unreachable and is not ported.
        SpotifyWebPlayer.setSpotifyShuffleMode(mode)
        shuffleState.value = mode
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

        PlaybackPlaylistBar.liked(listState, navController)
        PlaybackPlaylistTop.hold(listState)
        PrefetchPlaylistRows(listState, shown, headerRows = 1)
        PlaybackPlaylistBar.column(
            Modifier.fillMaxSize().nestedScroll(revealSearch),
            listState,
            PaddingValues(bottom = bottomChromeInset()),
            false,
            null,
            null,
            null,
            false,
            null,
            { scope: LazyListScope ->
                buildLikedList(
                    scope = scope,
                    songs = songs,
                    shown = shown,
                    query = query,
                    navController = navController,
                    likedSongsViewModel = likedSongsViewModel,
                    playerViewModel = playerViewModel,
                    context = context,
                    showSearchState = showSearchState,
                    queryState = queryState,
                    alphabeticalState = alphabeticalState,
                    shuffleState = shuffleState,
                    likedDownloadedState = likedDownloadedState,
                    savedIds = savedIds,
                    offlineUnavailableState = offlineUnavailableState,
                    downloadAction = downloadAction,
                    onShuffleModeChange = onShuffleModeChange,
                    onMenuSong = { menuSong = it },
                )
            },
            currentComposer,
            384,
            504,
        )
    }
}

/**
 * Adds the Liked Songs items to [scope]: the hero header, the no-results line when the
 * query matches nothing, and one row per visible track.
 */
private fun buildLikedList(
    scope: LazyListScope,
    songs: List<SongsModel>,
    shown: List<SongsModel>,
    query: String,
    navController: NavController,
    likedSongsViewModel: LikedSongsViewModel,
    playerViewModel: PlayerViewModel,
    context: Context,
    showSearchState: MutableState<Boolean>,
    queryState: MutableState<String>,
    alphabeticalState: MutableState<Boolean>,
    shuffleState: MutableState<SpotifyShuffleMode>,
    likedDownloadedState: MutableState<Boolean>,
    savedIds: Set<Int>?,
    offlineUnavailableState: State<Set<Int>>,
    downloadAction: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    onMenuSong: (SongsModel) -> Unit,
) {
    scope.item(key = "liked-header") {
        LikedHeader(
            scope = this,
            likedSongsViewModel = likedSongsViewModel,
            songs = songs,
            navController = navController,
            context = context,
            showSearchState = showSearchState,
            queryState = queryState,
            alphabeticalState = alphabeticalState,
            shuffleState = shuffleState,
            likedDownloadedState = likedDownloadedState,
            downloadAction = downloadAction,
            onShuffleModeChange = onShuffleModeChange,
        )
    }

    if (shown.isEmpty() && query.isNotBlank()) {
        scope.item(key = "no-results") {
            Text(
                text = "No liked songs match ‘$query’",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
            )
        }
    }

    scope.items(
        count = shown.size,
        key = { index -> playlistSongRowKey(index, shown[index]) },
    ) { index ->
        LikedSongRow(
            index = index,
            song = shown[index],
            isDownloaded = savedIds?.contains(shown[index].id) == true,
            offlineUnavailable = shown[index].id in offlineUnavailableState.value,
            shownList = shown,
            fullList = songs,
            likedSongsViewModel = likedSongsViewModel,
            playerViewModel = playerViewModel,
            context = context,
            onMenuSong = onMenuSong,
        )
    }
}

/**
 * The hero header of the Liked Songs list: back control, optional search row, title,
 * count, download, shuffle-mode menu and the play control, in one column.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun LikedHeader(
    scope: LazyItemScope,
    likedSongsViewModel: LikedSongsViewModel,
    songs: List<SongsModel>,
    navController: NavController,
    context: Context,
    showSearchState: MutableState<Boolean>,
    queryState: MutableState<String>,
    alphabeticalState: MutableState<Boolean>,
    shuffleState: MutableState<SpotifyShuffleMode>,
    likedDownloadedState: MutableState<Boolean>,
    downloadAction: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
) {
    val showSearch = showSearchState.value
    val query = queryState.value
    val alphabetical = alphabeticalState.value
    val shuffleMode = shuffleState.value
    val likedDownloaded = likedDownloadedState.value

    val likedColor = Color(Desk.likedColor(4281421402L))
    val likedColorDeep = Color(Desk.likedColor(4280431932L))
    val background = Modifier.fillMaxWidth().clipToBounds().playlistAmbience(
        CoverPaletteColors(likedColorDeep, likedColor, likedColor),
    )
    val headerBase = Desk.noStatusBarsPadding(background) as Modifier
    val headerModifier = PlaybackPlaylistUi.liked(headerBase.padding(horizontal = 20.dp)) as Modifier

    DeskPlaylistTools.likedStates(showSearchState, queryState, alphabeticalState, likedDownloadedState)
    PlaybackPlaylistUi.enter(queryState, null)
    DeskPlaylistTools.download(downloadAction)
    val sortToggle: () -> Unit = sortToggleAction(alphabeticalState)
    val playAction: () -> Unit = {
        playOrToggleLiked(
            likedSongsViewModel,
            songs,
            songs.any { it.id == likedSongsViewModel.currentSongId.value },
            likedSongsViewModel.currentSongPlayingState.value,
            context,
        )
    }

    Column(
        modifier = headerModifier,
        verticalArrangement = Arrangement.Top,
    ) {
        DeskHero.liked(likedSongsViewModel, shuffleState, scope, currentComposer)

        Box(
            modifier = Desk.heroModifier(Modifier.fillMaxWidth().height(58.dp)) as Modifier,
            contentAlignment = Alignment.TopStart,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = ZiroTextPrimary,
                modifier = Modifier
                    .size(30.dp)
                    .align(Alignment.CenterStart)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = clickEnabled(),
                        onClick = { navController.navigateUp() },
                    ),
            )
        }

        AnimatedVisibility(visible = showSearch) {
            PlaybackPlaylistUi.enter(queryState, null)
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextField(
                    value = query,
                    onValueChange = { queryState.value = it },
                    modifier = PlaybackPlaylistUi.field(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) as Modifier,
                    singleLine = true,
                    placeholder = { Text("Find in playlist", color = ZiroTextSecondary) },
                    shape = LookUi.round(9f),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = ZiroTextPrimary,
                        unfocusedTextColor = ZiroTextPrimary,
                        focusedContainerColor = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
                        unfocusedContainerColor = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = AppPalette,
                    ),
                )
                Surface(
                    modifier = Modifier
                        .height(48.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = sortToggle,
                        ),
                    shape = LookUi.round(9f),
                    color = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
                    contentColor = Color.Transparent,
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = PlaybackPlaylistUi.sortLabel(if (alphabetical) "A–Z" else "Sort"),
                            color = ZiroTextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(Desk.headerSpace(if (showSearch) 78f else 112f).dp))

        Text(
            text = "Liked Songs",
            modifier = (Desk.heroModifier(null) ?: Modifier) as Modifier,
            color = ZiroTextPrimary,
            fontSize = 34.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-1.1).sp,
        )
        Text(
            text = DeskLiked.count(songs, likedSongsViewModel, currentComposer),
            modifier = Desk.heroModifier(
                DeskLiked.retry(Modifier.padding(top = 5.dp), likedSongsViewModel) as Modifier
            ) as Modifier,
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )

        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Desk.heroModifier(Modifier.fillMaxWidth().height(88.dp)) as Modifier,
        ) {
            if (songs.isNotEmpty()) {
                Icon(
                    imageVector = if (likedDownloaded) {
                        Icons.Default.CheckCircle
                    } else {
                        ImageVector.vectorResource(R.drawable.ic_download)
                    },
                    contentDescription = "Download liked songs",
                    tint = if (likedDownloaded) AppPalette else ZiroTextSecondary,
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = clickEnabled(),
                            onClick = downloadAction,
                        ),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (songs.isNotEmpty()) {
                SpotifyShuffleModeMenu(
                    mode = shuffleMode,
                    onModeChange = onShuffleModeChange,
                    size = 28.dp,
                )
                Spacer(modifier = Modifier.width(20.dp))
                val playing = likedSongsViewModel.currentSongPlayingState.value
                val current = songs.any { it.id == likedSongsViewModel.currentSongId.value }
                PlaybackPlaylistBar.likedPlay(playAction)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = LookUi.bgd(
                        Modifier
                            .size(58.dp)
                            .clip(CircleShape),
                        ZiroRed.value.toLong(),
                        null,
                        2,
                        null,
                    ).clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = playAction,
                    ),
                ) {
                    Icon(
                        painter = painterResource(
                            id = if (current && playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com,
                        ),
                        contentDescription = if (current && playing) "Pause" else "Play",
                        modifier = Modifier.size(27.dp),
                        tint = ZiroBackground,
                    )
                }
            }
        }
        DeskRows.header(currentComposer)
    }
}

/**
 * One liked track row. The row is wrapped in [SwipeSongRow], whose two actions queue the
 * track or restart it from the full list. The row shows the index and tail slots of the
 * Desk row layout, the cover, the playing-aware title, the artist line and the dots menu.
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
) {
    DeskSongRow(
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
    )
}

/**
 * The track row shared by the Liked Songs and Playlist pages. It shows the Desk index
 * and tail slots, the cover, the playing-aware title and the artist line, and the dots
 * menu. Tapping the row calls [onPlay], long-press and the dots call [onMenu], and the
 * swipe actions call [onQueue] and [onRestart]. [showSavedIn] adds the heart control the
 * Playlist page shows before the dots; the Liked Songs page does not show it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DeskSongRow(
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
) {
    LaunchedEffect(song) { NativePrefetch.row(song) }
    val fields = DeskRowFields(index, isCurrent, song)

    SongSwipeRow(onQueue, onRestart) {
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = DeskHover.modifier(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 7.dp)
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = onMenu,
                        onClick = onPlay,
                    ),
            ) as Modifier,
        ) {
            DeskRows.index(fields, this, currentComposer)
            com.music.spotui.ui.components.ResilientArtworkImage(
                url = song.coverUri,
                compact = true,
                modifier = Modifier
                    .size(52.dp)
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
            }
            DeskRows.tail(fields, this, currentComposer)
            if (isDownloaded) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Filled.CheckCircle,
                    contentDescription = com.music.spotui.stream.Lang.t("Downloaded"),
                    tint = Color(0xFF1DB954),
                    modifier = Modifier.padding(end = 4.dp).size(16.dp),
                )
            }
            if (showSavedIn) {
                SavedInTrackControl(song, LocalContext.current)
            }
            Icon(
                painter = painterResource(id = R.drawable.ic_dots),
                contentDescription = "Track options",
                tint = ZiroTextSecondary,
                modifier = Desk.dotsModifier(
                    Modifier
                        .size(44.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onMenu,
                        )
                        .padding(12.dp)
                ) as Modifier,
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
    } else {
        val first = songs.first()
        likedSongsViewModel.updateQueue(songs)
        likedSongsViewModel.updateSongState(
            first.coverUri,
            first.title,
            first.singer,
            true,
            first.id,
            0,
            "Liked Songs",
        )
        SongPlayer.playSong(first.url, context)
        NativePrefetch.row(first)
    }
}

/**
 * Returns the sort-toggle action. The shipped build wraps the toggle with
 * `PlaybackPlaylistUi.sort`, which lets the bar relabel the control while it is edited.
 */
@Suppress("UNCHECKED_CAST")
private fun sortToggleAction(alphabeticalState: MutableState<Boolean>): () -> Unit =
    PlaybackPlaylistUi.sort({ alphabeticalState.value = !alphabeticalState.value }) as () -> Unit

/**
 * The enabled flag for the header's click targets. The shipped click masks take the
 * Desk control state only while the Desk layout is active. Otherwise the targets
 * stay enabled.
 */
private fun clickEnabled(): Boolean = if (Desk.isActive()) Desk.controls(false) else true

/**
 * The captured row values that the Desk row helpers read by field name. The helpers
 * look up the names `$index`, `$isCurrent` and `$song`.
 */
private class DeskRowFields(
    @JvmField val `$index`: Int,
    @JvmField val `$isCurrent`: Boolean,
    @JvmField val `$song`: SongsModel,
)
