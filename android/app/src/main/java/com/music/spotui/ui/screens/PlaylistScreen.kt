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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.screens

import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.style.URLSpan
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.desk.Desk
import com.music.spotui.desk.DeskHero
import com.music.spotui.desk.DeskPlaylistTools
import com.music.spotui.desk.DeskRows
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.Palette
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackPlaylistBar
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SpotifyShuffleModeMenu
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.util.Locale

/**
 * Playlist page. A header with the cover, owner, facts and controls (back, download,
 * shuffle mode, play), then the track list. The header switches to the Discover Weekly
 * layout when the playlist name contains that phrase. The list filters by title or
 * artist through the search row, and it keeps its scroll position through
 * [PlaybackPlaylistTop].
 *
 * The page background, the corner shapes and the sticky bar go through [LookUi],
 * [PlaybackPlaylistBar] and [PlaybackPlaylistUi]. Track rows share [DeskSongRow] with
 * the Liked Songs page. Each track shown is offered to [NativePrefetch.row], and the
 * download action opens the shared confirmation panel.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun PlaylistScreen(navController: NavController, playlistId: String, playlistName: String = "") {

    val playlistViewModel: PlaylistViewModel = hiltViewModel()
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val openStartMs = remember(playlistId) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        playlistViewModel.preparePlaylist(playlistId)
        t0
    }
    val songsResp by playlistViewModel.songs.collectAsState()
    val playlistResp by playlistViewModel.playlist.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(playlistId) {
        playlistViewModel.loadPlaylist(playlistId)
    }
    RefreshCatalogOnConnectionChange { playlistViewModel.loadPlaylist(playlistId) }

    val rawSongs = (songsResp as? Response.Success)?.data.orEmpty()
    LaunchedEffect(playlistId, rawSongs.isNotEmpty()) {
        if (rawSongs.isNotEmpty()) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - openStartMs).coerceAtLeast(0L)
            android.util.Log.i("SpotishitCache", "PlaylistScreen($playlistId) rows visible: count=${rawSongs.size} openToRowsMs=$elapsed")
        }
    }
    // The sort choice belongs to this playlist. The rows, the queue and playback all use
    // the sorted order, so the list on screen is the order that plays. The stored choice
    // is read from the per-playlist store each time the playlist is entered, rather than
    // restored from saved instance state, so one playlist's choice cannot leak into another.
    var sortKey by remember(playlistId) {
        mutableStateOf(PlaylistSortStore.load(context, playlistId).key())
    }
    var sortSheetOpen by rememberSaveable { mutableStateOf(false) }
    val sort = PlaylistSort.fromKey(sortKey)
    // Rows with no metadata (no title, singer or artwork) are dropped before sorting, so the list,
    // the header count and the queue built from it all use the same rows. The "Skip unavailable
    // tracks" switch is read each time this page is composed, so a change in Settings applies here.
    val songs = remember(rawSongs, sort) {
        sortPlaylistSongs(PlaybackTransitionGuard.withoutBlankRows(rawSongs), sort)
    }
    val skipUnavailable = remember(context) { PlaybackTransitionGuard.refresh(context) }
    if (sortSheetOpen) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sortKey = it.key()
                PlaylistSortStore.save(context, playlistId, it)
                sortSheetOpen = false
            },
            onDismiss = { sortSheetOpen = false },
        )
    }
    // Fallback card while the playlist response is missing. The shipped build labels it
    // as a playlist and reports the tracks it already has.
    val fallbackCover = Api.playlistCover(playlistId).ifBlank {
        remember(rawSongs) { rawSongs.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty() }
    }
    val playlist = (playlistResp as? Response.Success)?.data?.let {
        it.copy(coverUri = it.coverUri.ifBlank { fallbackCover })
    }
        ?: AlbumsModel(
            id = playlistId.hashCode() and 0x7fffffff,
            artists = "",
            coverUri = fallbackCover,
            name = playlistName,
            time = "",
            type = "playlist",
            trackCount = songs.size,
        )

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, contextId = "playlist:$playlistId")
        }
    }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        if (songsResp is Response.Loading) {
            Loader()
            return@Surface
        }
        if (songsResp is Response.Error) {
            CatalogUnavailable("Couldn't load this playlist", Modifier.fillMaxSize()) {
                playlistViewModel.loadPlaylist(playlistId)
            }
            return@Surface
        }

        // Palette colours start from the theme tokens and are replaced when the cover
        // has been analysed. The state object itself is handed to the bar and the
        // playlist UI helpers, which read its value.
        val paletteState = remember(playlist.coverUri) {
            mutableStateOf(CoverPaletteColors(AppBackground, ZiroSurfaceSoft, ZiroRed))
        }
        LaunchedEffect(playlist.coverUri) {
            if (playlist.coverUri.isNotBlank()) {
                Palette().extractCoverPalette(context, playlist.coverUri) { colors ->
                    paletteState.value = colors
                }
            }
        }

        // The query lives in a MutableState because the shared playlist UI helpers read it.
        val queryState = rememberSaveable { mutableStateOf("") }
        val query = queryState.value

        // Visible rows: the query filter over the full list. The queue uses the full list.
        val shown: List<SongsModel> = remember(songs, query) {
            if (query.isBlank()) {
                songs
            } else {
                songs.filter {
                    it.title.contains(query, ignoreCase = true) ||
                        it.singer.contains(query, ignoreCase = true)
                }
            }
        }

        val savedIds = rememberDownloadedTrackIds(songs)
        val offlineUnavailableState = rememberOfflineUnavailableTrackIdsState(songs, savedIds)
        val downloadedState = remember(songs, savedIds) {
            mutableStateOf(songs.isNotEmpty() && songs.all { savedIds?.contains(it.id) == true })
        }

        // A current track is one of this playlist's tracks that is also playing.
        val playing = songs.any { PlaybackTransitionGuard.isCurrent(it, playlistViewModel.currentSongId.value) } &&
            playlistViewModel.currentSongPlayingState.value

        val title = playlist.name.ifBlank { playlistName }
        val weekly = title.contains("discover weekly", ignoreCase = true)
        val madeForYou = isMadeForYouOwner(playlist.artists)
        val durationText = playlistDurationText(songs)
        // The header shows the playlist's track count less the blank rows that the list drops.
        val removedRows = rawSongs.size - songs.size
        val trackCount = maxOf(playlist.trackCount - removedRows, songs.size)

        // Scroll retention: the list state is kept per playlist and back-stack entry.
        val createdState = remember(playlistId) { LazyListState() }
        val listState =
            PlaybackPlaylistTop.state(createdState, currentComposer, playlistId) as LazyListState
        val showSearch = remember(playlistId) { mutableStateOf(false) }
        val revealSearch = remember(listState, showSearch, queryState) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput && queryState.value.isBlank()) {
                        if (available.y > 0f && listState.firstVisibleItemIndex <= 1 &&
                            listState.firstVisibleItemScrollOffset == 0 && !showSearch.value
                        ) {
                            showSearch.value = true
                            listState.requestScrollToItem(0)
                        } else if (available.y < 0f) {
                            showSearch.value = false
                        }
                    }
                    return Offset.Zero
                }
            }
        }

        // The shuffle menu starts from the web player's mode; an unknown mode shows Off.
        val shuffleState = remember {
            mutableStateOf(
                SpotifyWebPlayer.spotifyShuffleMode.takeUnless {
                    it == SpotifyShuffleMode.UNKNOWN
                } ?: SpotifyShuffleMode.OFF
            )
        }

        val downloadAction: () -> Unit = {
            DownloadPanel.show(context, songs, savedIds)
        }

        // The shipped handler stores the mode and returns here. The playback branch that
        // follows in the shipped bytecode is unreachable and is not ported.
        val onShuffleModeChange: (SpotifyShuffleMode) -> Unit = { mode ->
            SpotifyWebPlayer.setSpotifyShuffleMode(mode)
            shuffleState.value = mode
        }

        val playAction: () -> Unit = {
            val current = songs.any { PlaybackTransitionGuard.isCurrent(it, playlistViewModel.currentSongId.value) }
            playOrTogglePlaylist(
                playlistViewModel = playlistViewModel,
                songs = songs,
                current = current,
                playing = current && playlistViewModel.currentSongPlayingState.value,
                context = context,
                playlistName = title,
                skip = skipUnavailable,
            )
        }

        PlaybackPlaylistBar.bar(
            listState,
            weekly,
            playlist,
            title,
            playlistName,
            paletteState,
            trackCount,
            durationText,
            downloadedState,
            playing,
            navController,
            downloadAction,
            onShuffleModeChange,
            shuffleState,
            playAction,
        )

        LaunchedEffect(playlist.name, shown.firstOrNull()?.id, shown.size) {
            if (shown.isNotEmpty()) {
                NativePrefetch.offer(shown.take(10), context, false)
            }
        }
        PrefetchPlaylistRows(listState, shown, headerRows = 2)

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
                PlaybackPlaylistUi.enter(queryState, paletteState)

                scope.item(key = "playlist-search") {
                    if (showSearch.value || query.isNotBlank()) {
                        PlaybackPlaylistUi.enter(queryState, null)
                        PlaylistSearchBar(
                            query = query,
                            sortLabel = sort.label(),
                            onQueryChange = { queryState.value = it },
                            onSort = { sortSheetOpen = true },
                        )
                    }
                }

                scope.item(key = "playlist-header") {
                    if (weekly) {
                        DiscoverWeeklyHeader(
                            playlist = playlist,
                            title = title,
                            description = discoverWeeklyCopy(playlist.artists),
                            palette = paletteState.value,
                            trackCount = trackCount,
                            durationText = durationText,
                            downloaded = downloadedState.value,
                            playing = playing,
                            onBack = { navController.navigateUp() },
                            onDownload = downloadAction,
                            onShuffleModeChange = onShuffleModeChange,
                            shuffleMode = shuffleState.value,
                            onPlay = playAction,
                            sortLabel = sort.label(),
                            onSort = { sortSheetOpen = true },
                        )
                    } else {
                        SpotifyPlaylistHeader(
                            playlist = playlist,
                            title = title,
                            palette = paletteState.value,
                            madeForYou = madeForYou,
                            trackCount = trackCount,
                            durationText = durationText,
                            downloaded = downloadedState.value,
                            playing = playing,
                            onDescriptionLink = { url, label ->
                                openPlaylistDescriptionLink(navController, context, url, label)
                            },
                            onBack = { navController.navigateUp() },
                            onDownload = downloadAction,
                            onShuffleModeChange = onShuffleModeChange,
                            shuffleMode = shuffleState.value,
                            onPlay = playAction,
                            sortLabel = sort.label(),
                            onSort = { sortSheetOpen = true },
                        )
                    }
                }

                if (shown.isEmpty() && query.isNotBlank()) {
                    scope.item(key = "no-playlist-results") {
                        Text(
                            text = "No songs match ‘$query’",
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
                    val song = shown[index]
                    DeskSongRow(
                        index = index,
                        song = song,
                        isCurrent = PlaybackTransitionGuard.isCurrent(song, playlistViewModel.currentSongId.value),
                        playing = playlistViewModel.currentSongPlayingState.value,
                        showSavedIn = true,
                        isDownloaded = savedIds?.contains(song.id) == true,
                        offlineUnavailable = song.id in offlineUnavailableState.value,
                        onPlay = {
                            // Tracks with an address can still be played by a search provider.
                            val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable)
                            if (target != null) {
                                val picked = shown[target]
                                playlistViewModel.updateQueue(shown)
                                playlistViewModel.updateSongState(
                                    picked.coverUri,
                                    picked.title,
                                    picked.singer,
                                    true,
                                    picked.id,
                                    target,
                                    playlist.name,
                                )
                                SongPlayer.playSong(picked.url, context)
                                NativePrefetch.row(picked)
                            }
                        },
                        onQueue = { playerViewModel.addToQueue(song) },
                        onRestart = {
                            val fullIndex = songs.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: index
                            playlistViewModel.updateQueue(songs)
                            playlistViewModel.updateSongState(
                                song.coverUri,
                                song.title,
                                song.singer,
                                true,
                                song.id,
                                fullIndex,
                                playlist.name,
                            )
                            SongPlayer.playSong(song.url, context)
                            NativePrefetch.row(song)
                            Lang.toast(context, "Reloading Spotify • playing ${song.title}", 0)
                                .show()
                        },
                        onMenu = { menuSong = song },
                    )
                }
            },
            currentComposer,
            390,
            504,
        )
    }
}

@Composable
internal fun PrefetchPlaylistRows(listState: LazyListState, songs: List<SongsModel>, headerRows: Int) {
    val context = LocalContext.current
    LaunchedEffect(listState, songs, headerRows) {
        if (songs.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            if (listState.isScrollInProgress) return@snapshotFlow null
            val first = (listState.firstVisibleItemIndex - headerRows).coerceAtLeast(0)
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: headerRows
            val end = maxOf(first + 12, last - headerRows + 1 + 6).coerceAtMost(songs.size)
            first to end
        }.collectLatest { viewport ->
            val (first, end) = viewport ?: return@collectLatest
            if (first > 0) delay(350L)
            if (first < end) {
                SongPlayer.prefetchSongs(songs.subList(first, end), context, count = 16)
            }
        }
    }
}

/**
 * Starts or pauses the playlist. A current track updates the queue first. A playing
 * current track pauses, a paused current track resumes, and otherwise the full list
 * replaces the queue and playback starts from its first track.
 */
private fun playOrTogglePlaylist(
    playlistViewModel: PlaylistViewModel,
    songs: List<SongsModel>,
    current: Boolean,
    playing: Boolean,
    context: Context,
    playlistName: String,
    skip: Boolean,
) {
    if (current) {
        playlistViewModel.updateQueue(songs)
    }
    if (playing) {
        playlistViewModel.setPlaying(false)
    } else if (current) {
        playlistViewModel.setPlaying(true)
    } else if (songs.isNotEmpty()) {
        playlistViewModel.updateQueue(songs)
        // Playback starts at the first row that can play. With no playable row, the first row is used
        // and the failure path passes over the rest of the list.
        val start = PlaybackTransitionGuard.firstPlayableIndex(songs, skip).coerceAtLeast(0)
        val first = songs[start]
        playlistViewModel.updateSongState(
            first.coverUri,
            first.title,
            first.singer,
            true,
            first.id,
            start,
            playlistName,
        )
        SongPlayer.playSong(first.url, context)
        NativePrefetch.row(first)
    }
}

/** Draws the playlist tint and fades every layer into the same background as its rows. */
internal fun Modifier.playlistAmbience(palette: CoverPaletteColors): Modifier = drawWithCache {
    val background = Color(ThemeStore.map(AppBackground.toArgb()))
    val primary = Offset(size.width * 0.28f, size.height * 0.35f)
    val secondary = Offset(size.width * 0.88f, size.height * 0.38f)
    val primaryRadius = (size.maxDimension * 0.72f).coerceAtLeast(1f)
    val secondaryRadius = (size.maxDimension * 0.8f).coerceAtLeast(1f)
    val base = Brush.verticalGradient(listOf(palette.secondary, palette.primary, background))
    val primaryGlow = Brush.radialGradient(
        listOf(palette.accent.copy(alpha = 0.58f), Color.Transparent),
        center = primary,
        radius = primaryRadius,
    )
    val secondaryGlow = Brush.radialGradient(
        listOf(palette.primary.copy(alpha = 0.52f), Color.Transparent),
        center = secondary,
        radius = secondaryRadius,
    )
    val fade = Brush.verticalGradient(
        0f to background.copy(alpha = 0f),
        0.42f to background.copy(alpha = 0.12f),
        0.72f to background.copy(alpha = 0.78f),
        0.93f to background,
        1f to background,
    )
    onDrawBehind {
        drawRect(base)
        drawCircle(primaryGlow, primaryRadius, primary)
        drawCircle(secondaryGlow, secondaryRadius, secondary)
        drawRect(Color.Black.copy(alpha = 0.2f))
        drawRect(fade)
    }
}

@Composable
internal fun BoxScope.PlaylistAmbience(palette: CoverPaletteColors, alpha: Float = 1f) {
    if (!Desk.ambience(true)) return
    Box(Modifier.matchParentSize().graphicsLayer(alpha = alpha, clip = true).playlistAmbience(palette))
}

/**
 * Discover Weekly header: a square cover with the ambience above it, the title, a weekly
 * description, a "Made for you" owner line, the facts line, the action row and the Desk
 * playlist header slot.
 */
@Composable
private fun DiscoverWeeklyHeader(
    playlist: AlbumsModel,
    title: String,
    description: String,
    palette: CoverPaletteColors,
    trackCount: Int,
    durationText: String,
    downloaded: Boolean,
    playing: Boolean,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    sortLabel: String,
    onSort: () -> Unit,
) {
    if (DeskHero.playlist(
            playlist,
            currentComposer,
            downloaded,
            playing,
            onDownload,
            onShuffleModeChange,
            shuffleMode,
            onPlay,
            sortLabel,
            onSort,
        )
    ) {
        return
    }

    Column(
        modifier = PlaybackPlaylistUi.hero(
            LookUi.bgd(
                Modifier.fillMaxWidth(),
                AppBackground.value.toLong(),
                null,
                2,
                null,
            ),
            palette,
        ) as Modifier,
    ) {
        Box(
            modifier = LookUi.bgd(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(Desk.aspect(1.22f)),
                Color(0xFF171717).value.toLong(),
                null,
                2,
                null,
            ),
            contentAlignment = Alignment.TopStart,
        ) {
            GlideImage(
                model = playlist.coverUri,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                loading = placeholder(R.drawable.placeholder),
                failure = placeholder(R.drawable.placeholder),
            )
            PlaylistAmbience(palette = palette, alpha = 0.22f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.05f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.78f),
                            ),
                            startY = 0f,
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.TopStart,
            ) {
                Surface(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onBack),
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.32f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.size(29.dp),
                        )
                    }
                }
            }
            Text(
                text = title,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                color = Color.White,
                fontSize = 42.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.9).sp,
                lineHeight = 44.sp,
            )
        }

        Text(
            text = description,
            modifier = Modifier.padding(start = 20.dp, top = 18.dp, end = 20.dp),
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        )

        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, top = 14.dp, end = 20.dp),
        ) {
            SpotuiCircularLogo(modifier = Modifier.size(34.dp))
            Text(
                text = "Made for you",
                modifier = Modifier.padding(start = 9.dp),
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        val facts = listOf(
            durationText,
            if (trackCount > 0) "$trackCount songs" else "",
            "Updated Monday",
        ).filter { it.isNotBlank() }.joinToString(" • ")
        Text(
            text = facts,
            modifier = Modifier.padding(start = 20.dp, top = 15.dp, end = 20.dp),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
        )

        PlaylistActions(
            downloaded = downloaded,
            playing = playing,
            onDownload = onDownload,
            onShuffleModeChange = onShuffleModeChange,
            shuffleMode = shuffleMode,
            onPlay = onPlay,
            sortLabel = sortLabel,
            onSort = onSort,
        )
        DeskRows.playlistHeader(currentComposer)
    }
}

/**
 * Standard playlist header: a large square cover with the ambience above it, the title,
 * an expandable description, the owner avatar and name, the facts line, the action row
 * and the Desk playlist header slot.
 */
@Composable
private fun SpotifyPlaylistHeader(
    playlist: AlbumsModel,
    title: String,
    palette: CoverPaletteColors,
    madeForYou: Boolean,
    trackCount: Int,
    durationText: String,
    downloaded: Boolean,
    playing: Boolean,
    onDescriptionLink: (String, String) -> Unit,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    sortLabel: String,
    onSort: () -> Unit,
) {
    if (DeskHero.playlist(
            playlist,
            currentComposer,
            downloaded,
            playing,
            onDownload,
            onShuffleModeChange,
            shuffleMode,
            onPlay,
            sortLabel,
            onSort,
        )
    ) {
        return
    }

    var descriptionExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = PlaybackPlaylistUi.hero(
            LookUi.bgd(
                Modifier.fillMaxWidth(),
                AppBackground.value.toLong(),
                null,
                2,
                null,
            ),
            palette,
        ) as Modifier,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopStart,
        ) {
            PlaylistAmbience(palette = palette)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                PlaylistBackButton(onBack = onBack)
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    GlideImage(
                        model = playlist.coverUri,
                        contentDescription = null,
                        modifier = Modifier
                            .size(248.dp)
                            .clip(LookUi.round(7f)),
                        contentScale = ContentScale.Crop,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                    )
                }
                Text(
                    text = title,
                    modifier = Modifier.padding(start = 20.dp, top = 22.dp, end = 20.dp),
                    color = ZiroTextPrimary,
                    fontSize = 29.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.4).sp,
                    lineHeight = 33.sp,
                )
                Spacer(modifier = Modifier.height(20.dp))
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            if (playlist.time.isNotBlank()) {
                LinkedPlaylistDescription(
                    description = playlist.descriptionHtml,
                    fallback = playlist.time,
                    expanded = descriptionExpanded,
                    onExpandedChange = { descriptionExpanded = it },
                    onLink = onDescriptionLink,
                    modifier = Modifier.padding(start = 20.dp, top = 2.dp, end = 20.dp),
                )
            }

            Row(
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 20.dp, top = 13.dp, end = 20.dp),
            ) {
                if (madeForYou) {
                    SpotuiCircularLogo(modifier = Modifier.size(32.dp))
                } else {
                    PlaylistOwnerAvatars(
                        ownerImageUri = playlist.ownerImageUri,
                        artists = playlist.artists,
                        collaborative = playlist.collaborative,
                    )
                }
                Text(
                    text = if (madeForYou) {
                        "Made for you"
                    } else {
                        playlist.artists.ifBlank { "Spotishit" }
                    },
                    modifier = Modifier.padding(start = 9.dp),
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (playlist.collaborative && !madeForYou) {
                    Text(
                        text = "  + collaborators",
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                    )
                }
            }

            PlaylistFacts(
                trackCount = trackCount,
                durationText = durationText,
                collaborative = playlist.collaborative,
                madeForYou = madeForYou,
            )
            PlaylistActions(
                downloaded = downloaded,
                playing = playing,
                onDownload = onDownload,
                onShuffleModeChange = onShuffleModeChange,
                shuffleMode = shuffleMode,
                onPlay = onPlay,
                sortLabel = sortLabel,
                onSort = onSort,
            )
            DeskRows.playlistHeader(currentComposer)
        }
    }
}

/**
 * Playlist description as clickable text. Links inside the provider HTML become red,
 * underlined spans; tapping one opens the playlist it points at, or the link itself.
 * The text is limited to three lines until it is expanded.
 */
@Composable
private fun LinkedPlaylistDescription(
    description: String,
    fallback: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onLink: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val annotated = remember(description, fallback) {
        annotatedPlaylistDescription(description, fallback)
    }
    ClickableText(
        text = annotated,
        modifier = modifier,
        style = TextStyle(
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        ),
        overflow = TextOverflow.Ellipsis,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        onClick = { offset ->
            val range = annotated.getStringAnnotations(PLAYLIST_LINK_TAG, offset, offset)
                .firstOrNull()
            if (range == null) {
                onExpandedChange(!expanded)
            } else {
                onLink(range.item, annotated.text.substring(range.start, range.end))
            }
        },
    )
}

/**
 * Builds the description text. Blank HTML falls back to the playlist time line. URL
 * spans from the HTML are kept as tagged annotations so [LinkedPlaylistDescription] can
 * open them.
 */
private fun annotatedPlaylistDescription(description: String, fallback: String): AnnotatedString {
    if (description.isBlank()) {
        return AnnotatedString(fallback)
    }
    val html = HtmlCompat.fromHtml(description, HtmlCompat.FROM_HTML_MODE_COMPACT)
    val builder = AnnotatedString.Builder(html.toString())
    for (span in html.getSpans(0, html.length, URLSpan::class.java)) {
        val start = html.getSpanStart(span).coerceIn(0, builder.length)
        val end = html.getSpanEnd(span).coerceIn(start, builder.length)
        if (start < end && span.url.isNotBlank()) {
            builder.addStyle(
                SpanStyle(
                    color = ZiroRed,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.Underline,
                ),
                start,
                end,
            )
            builder.addStringAnnotation(PLAYLIST_LINK_TAG, span.url, start, end)
        }
    }
    return builder.toAnnotatedString()
}

/**
 * The back control of the standard header. It is hidden while the Desk layout is active.
 */
@Composable
internal fun PlaylistBackButton(onBack: () -> Unit) {
    if (Desk.isActive()) {
        return
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 20.dp),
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
                    onClick = onBack,
                ),
        )
    }
}

/**
 * The playlist owner picture. A blank URL shows the first letter of the owner name on a
 * red circle. A collaborative playlist adds the Spotishit logo to the right.
 */
@Composable
private fun PlaylistOwnerAvatars(
    ownerImageUri: String,
    artists: String,
    collaborative: Boolean,
) {
    Box(
        modifier = Modifier
            .width(if (collaborative) 50.dp else 32.dp)
            .height(32.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        if (ownerImageUri.isNotBlank()) {
            GlideImage(
                model = ownerImageUri,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(32.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
                loading = placeholder(R.drawable.placeholder),
                failure = placeholder(R.drawable.placeholder),
            )
        } else {
            Box(
                modifier = LookUi.bgd(
                    Modifier
                        .align(Alignment.CenterStart)
                        .size(32.dp)
                        .clip(CircleShape),
                    ZiroRed.copy(alpha = 0.88f).value.toLong(),
                    null,
                    2,
                    null,
                ) as Modifier,
                contentAlignment = Alignment.Center,
            ) {
                val initial = artists.trim().firstOrNull()
                    ?.toString()
                    ?.uppercase(Locale.ROOT)
                    ?: "S"
                Text(
                    text = initial,
                    color = ZiroBackground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                )
            }
        }
        if (collaborative) {
            SpotuiCircularLogo(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(32.dp)
                    .border(2.dp, ZiroBackground, CircleShape),
                contentDescription = "Collaborators",
            )
        }
    }
}

/**
 * The circular Spotishit mark. [contentDescription] is read by accessibility services.
 */
@Composable
private fun SpotuiCircularLogo(
    modifier: Modifier = Modifier,
    contentDescription: String = "Spotishit",
) {
    Box(
        modifier = LookUi.bgd(
            modifier.clip(CircleShape),
            Color.Black.value.toLong(),
            null,
            2,
            null,
        ) as Modifier,
        contentAlignment = Alignment.TopStart,
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = contentDescription,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.12f
                    scaleY = 1.12f
                },
            contentScale = ContentScale.Crop,
        )
    }
}

/**
 * The facts line: visibility, duration and track count, separated by bullets. Blank
 * parts are dropped.
 */
@Composable
private fun PlaylistFacts(
    trackCount: Int,
    durationText: String,
    collaborative: Boolean,
    madeForYou: Boolean,
) {
    Text(
        text = playlistFactsText(trackCount, durationText, collaborative, madeForYou),
        modifier = Modifier.padding(start = 20.dp, top = 13.dp, end = 20.dp),
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        overflow = TextOverflow.Ellipsis,
        softWrap = false,
        maxLines = 2,
    )
}

/**
 * The header action row: the download toggle on the left, then the sort control, the
 * shuffle-mode menu and the round play control on the right. The sort control sits in
 * the header itself, so it is visible when the list opens, on every header variant.
 */
@Composable
private fun PlaylistActions(
    downloaded: Boolean,
    playing: Boolean,
    onDownload: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    sortLabel: String,
    onSort: () -> Unit,
) {
    // The Desk tools take their arguments in the order playing, downloaded, play, shuffle,
    // mode, download, sort action, sort label, composer. The sort action goes through the
    // playback playlist wrapper, as the search row's sort control does, and opens the same
    // sort sheet as the phone header.
    if (DeskPlaylistTools.actions(
            playing,
            downloaded,
            onPlay,
            onShuffleModeChange,
            shuffleMode,
            onDownload,
            PlaybackPlaylistUi.sort(onSort),
            sortLabel,
            currentComposer,
        )
    ) {
        return
    }

    Row(
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(86.dp)
            .padding(horizontal = 20.dp),
    ) {
        Surface(
            modifier = Modifier
                .size(36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDownload,
                ),
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(
                1.2.dp,
                if (downloaded) ZiroRed else ZiroTextSecondary,
            ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (downloaded) {
                        Icons.Default.CheckCircle
                    } else {
                        ImageVector.vectorResource(R.drawable.ic_download)
                    },
                    contentDescription = "Download playlist",
                    tint = if (downloaded) ZiroRed else ZiroTextSecondary,
                    modifier = Modifier.size(if (downloaded) 25.dp else 20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            modifier = Modifier
                .height(36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSort,
                ),
            shape = RoundedCornerShape(11.dp),
            color = ZiroSurfaceSoft,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = sortLabel,
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        SpotifyShuffleModeMenu(
            mode = shuffleMode,
            onModeChange = onShuffleModeChange,
            size = 29.dp,
        )
        Spacer(modifier = Modifier.width(20.dp))
        Surface(
            modifier = Modifier
                .size(58.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlay,
                ),
            shape = CircleShape,
            color = ZiroRed,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(
                        id = if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com,
                    ),
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = ZiroBackground,
                    modifier = Modifier.size(27.dp),
                )
            }
        }
    }
}

/**
 * The playlist search row: a filter field and the sort pill, both fitted into the
 * shared playlist bar material. The sort action is routed through the playlist
 * tools so a Desk layout can take it over.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistSearchBar(
    query: String,
    sortLabel: String,
    onQueryChange: (String) -> Unit,
    onSort: () -> Unit,
) {
    if (DeskPlaylistTools.capture(onSort)) {
        return
    }
    val sortToggle = PlaybackPlaylistUi.sort(onSort) as () -> Unit
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = (Desk.noStatusBarsPadding(
            LookUi.bgd(
                Modifier.fillMaxWidth(),
                PlaybackPlaylistUi.color(false),
                null,
                2,
                null,
            )
        ) as Modifier).padding(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 14.dp),
    ) {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = PlaybackPlaylistUi.field(
                Modifier
                    .weight(1f)
                    .height(48.dp)
            ) as Modifier,
            singleLine = true,
            placeholder = {
                Text(
                    text = "Find in playlist",
                    color = ZiroTextSecondary,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = ZiroTextPrimary,
                )
            },
            shape = LookUi.round(11f),
            colors = TextFieldDefaults.colors(
                focusedTextColor = ZiroTextPrimary,
                unfocusedTextColor = ZiroTextPrimary,
                focusedContainerColor = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
                unfocusedContainerColor = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = ZiroRed,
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
            shape = LookUi.round(11f),
            color = Color(PlaybackPlaylistUi.color(true)).copy(alpha = 0.92f),
            contentColor = Color.Transparent,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = PlaybackPlaylistUi.sortLabel(sortLabel),
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Playlist track identity for list keys: the position plus the Spotify track id, or the
 * local track id when the Spotify id is blank. The position keeps duplicate tracks apart.
 */
fun playlistSongRowKey(index: Int, song: SongsModel): String {
    val trackId = song.spotifyTrackId.ifBlank { song.id.toString() }
    return "$index:$trackId"
}

/**
 * Scroll positions remembered while the process is alive: one for the Liked Songs page
 * and one per playlist id. Positions below zero are ignored when stored, and a missing
 * entry restores as -1.
 */
object PlaylistViewportMemory {
    private var likedSongsPosition: Int = -1
    private val playlistPositions: MutableMap<String, Int> = HashMap()

    @JvmStatic
    fun rememberLikedSongsPosition(position: Int) {
        if (position >= 0) {
            likedSongsPosition = position
        }
    }

    @JvmStatic
    fun rememberPlaylistPosition(id: String?, position: Int) {
        if (id == null || position < 0) {
            return
        }
        playlistPositions[id] = position
    }

    @JvmStatic
    fun restoreLikedSongsPosition(): Int = likedSongsPosition

    @JvmStatic
    fun restorePlaylistPosition(id: String?): Int {
        if (id == null) {
            return -1
        }
        return playlistPositions[id] ?: -1
    }
}

/** Formats a duration in milliseconds as hours:minutes, or as a minute count under an hour. */
fun formatPlaylistDuration(durationMs: Long): String {
    if (durationMs <= 0) {
        return ""
    }
    val totalMinutes = durationMs / 60_000
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}"
    } else {
        "${minutes.coerceAtLeast(1)} min"
    }
}

/** Total duration of [songs] as text; tracks without a duration add nothing. */
fun playlistDurationText(songs: List<SongsModel>): String {
    var total = 0L
    for (song in songs) {
        total += song.durationMs.coerceAtLeast(0)
    }
    return formatPlaylistDuration(total)
}

/** Whether the owner name is Spotify, which the header shows as "Made for you". */
fun isMadeForYouOwner(owner: String): Boolean =
    owner.trim().equals("Spotify", ignoreCase = true)

/** Joins the non-blank parts of the playlist facts line with a bullet separator. */
fun playlistFactsText(
    trackCount: Int,
    durationText: String,
    collaborative: Boolean,
    madeForYou: Boolean,
): String {
    val visibility = when {
        madeForYou -> ""
        collaborative -> "Collaborative playlist"
        else -> "Public playlist"
    }
    return listOf(
        visibility,
        durationText,
        if (trackCount > 0) "$trackCount songs" else "",
    ).filter { it.isNotBlank() }.joinToString(" • ")
}

/** Extracts a 22-character Spotify playlist id from a playlist URL or URI. */
fun spotifyPlaylistIdFromLink(url: String): String? {
    val match = Regex(
        "(?i)(?:spotify:playlist:|open\\.spotify\\.com/playlist/)([a-z0-9]{22})",
    ).find(url.trim()) ?: return null
    return match.groupValues.getOrNull(1)
}

/**
 * Opens a description link. Playlist links navigate inside the app; other links are
 * handed to the system, and a failure shows a short message.
 */
private fun openPlaylistDescriptionLink(
    navController: NavController,
    context: Context,
    url: String,
    label: String,
) {
    val playlistId = spotifyPlaylistIdFromLink(url)
    if (playlistId != null) {
        navController.navigate(playlistRoute(playlistId, label.trim()))
        return
    }
    val opened = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    if (opened.isFailure) {
        Lang.toast(context, "Unable to open this link", 0).show()
    }
}

/** Picks one of four weekly descriptions from the playlist name. */
private fun discoverWeeklyCopy(name: String): String = listOf(
    "Your weekly mix of fresh finds, deep cuts, and future favorites. Updated every Monday.",
    "A new set of songs picked around what you love, ready for a fresh week of listening.",
    "Hidden gems and familiar sounds chosen for you, refreshed with a new mix every Monday.",
    "Your personal shortcut to new artists, unexpected favorites, and songs worth replaying.",
)[Math.floorMod(name.hashCode(), 4)]

/** Tag used for the playlist description's link annotations. */
private const val PLAYLIST_LINK_TAG = "playlist-description-link"
