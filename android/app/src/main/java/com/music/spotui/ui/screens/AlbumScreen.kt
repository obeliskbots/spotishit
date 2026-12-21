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

import com.music.spotui.ui.navigation.bottomChromeInset
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.LikedSongsScreen
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.AlbumViewModel

/**
 * Album page, laid out like a playlist page ([SumUpAlbumScreen]). The "Liked Songs" entry is handed to
 * [LikedSongsScreen] instead of the album layout.
 *
 * Backgrounds and corner shapes go through [LookUi] so the selected Look applies.
 * Track titles use [BeatReactiveTrackTitle], which draws the playing indicator for
 * the current track. The artist lines pass through [PlaybackArtists.singer]. Every
 * track the page shows or starts is offered to [NativePrefetch.row].
 */
@Composable
fun AlbumScreen(navController: NavController, albumName: String, artist: String = "", releaseDate: String = "") {


    val albumViewModel : AlbumViewModel = hiltViewModel()
    val songs by albumViewModel.songs.collectAsState()
    val albums by albumViewModel.albums.collectAsState()

    // Load this album's actual tracks from Spotify (by name, disambiguated by artist).
    LaunchedEffect(albumName, artist) {
        albumViewModel.loadAlbumSongs(albumName, artist)
    }

    val context = LocalContext.current

    // The surface paints nothing itself: the Look background drawn by LookUi.bgd
    // is what shows behind the page.
    Surface(
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        ),
        color = Color.Transparent,
        contentColor = Color.Transparent,
    ) {
        val albumsResponse = (albums as? Response.Success)?.data.orEmpty()
        val songsResponse = (songs as? Response.Success)?.data.orEmpty()

        when {
            albums is Response.Loading && songs is Response.Loading -> {
                Loader()
            }
            // The release list usually arrives first; the page waits for the album's own tracks
            // rather than drawing an empty track list.
            albumName != "Liked Songs" && songs is Response.Loading -> Loader()
            albumName != "Liked Songs" && songs is Response.Error ->
                com.music.spotui.update.CatalogUnavailable(Lang.t("Couldn't load this album"), Modifier.fillMaxSize()) {
                    albumViewModel.reloadAlbumSongs()
                }

            else -> {
                if (albumName == "Liked Songs"){
                    LikedSongsScreen(albumsResponse, songsResponse, navController, context)
                }
                else{
                    SumUpAlbumScreen(navController = navController,albumViewModel, albumsResponse, songsResponse, albumName, context, releaseDate)
                }
            }
        }
    }

}

/**
 * Album layout for a single album, built like a playlist page: the same collapsing top bar,
 * header (cover, title, artist, facts and action row), pull-down find bar with sort chips,
 * track rows with their menus, swipe-to-queue and download marks, and the same play,
 * shuffle-mode and sort controls. The album adds its library control to the action row and the
 * release footer under the songs. [albums] is the cached new-releases list and [songs] is this
 * album's track list. When the album is missing from [albums] (for example when it was opened
 * from search), a model is built from the first track.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SumUpAlbumScreen(
    navController: NavController,
    albumViewModel: AlbumViewModel,
    albums: List<AlbumsModel>,
    songs: List<SongsModel>,
    albumName: String,
    context: Context,
    releaseDate: String = "",
) {
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val details by albumViewModel.details.collectAsState()
    // The album's own order is the default; a sort chosen here is kept for this album.
    val sortId = "album:" + (details?.id?.takeIf { it.isNotBlank() } ?: albumName)
    var sortKey by remember(sortId) { mutableStateOf(PlaylistSortStore.load(context, sortId).key()) }
    var sortSheetOpen by rememberSaveable { mutableStateOf(false) }
    val sort = PlaylistSort.fromKey(sortKey)
    val albumSongs: List<SongsModel> = remember(songs, sort) {
        sortPlaylistSongs(PlaybackTransitionGuard.withoutBlankRows(songs), sort)
    }
    val skipUnavailable = remember(context) { PlaybackTransitionGuard.refresh(context) }
    if (sortSheetOpen) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sortKey = it.key()
                PlaylistSortStore.save(context, sortId, it)
                sortSheetOpen = false
            },
            onDismiss = { sortSheetOpen = false },
            album = true,
        )
    }

    val savedIds = rememberDownloadedTrackIds(albumSongs)
    val offlineUnavailableState = rememberOfflineUnavailableTrackIdsState(albumSongs, savedIds)
    val downloadedState = remember(albumSongs, savedIds) {
        mutableStateOf(albumSongs.isNotEmpty() && albumSongs.all { savedIds?.contains(it.id) == true })
    }

    // Warm the stream cache for the first few tracks so the first tap plays quickly.
    LaunchedEffect(albumSongs) {
        if (albumSongs.isNotEmpty()) {
            SongPlayer.prefetchSongs(albumSongs, context, contextId = "album:$albumName")
        }
    }

    val cached = remember(albums, albumName) { albums.firstOrNull { it.name == albumName } }
    val artistLine = cached?.artists?.ifBlank { null } ?: albumSongs.firstOrNull()?.singer.orEmpty()
    val album = AlbumsModel(
        id = cached?.id ?: (albumName.hashCode() and 0x7fffffff),
        artists = artistLine,
        coverUri = cached?.coverUri?.ifBlank { null } ?: albumSongs.firstOrNull()?.coverUri.orEmpty(),
        name = albumName,
        time = cached?.time ?: releaseDate,
        type = details?.type?.takeIf { it.isNotEmpty() } ?: cached?.type ?: "album",
        trackCount = albumSongs.size,
    )

    // The library state comes from the account: the album's Spotify id is known once the album
    // page has loaded, and the state is read from this session's confirmed changes or the Library list.
    val spotifyAlbumId = details?.id.orEmpty()
    var isAlbumLiked by remember(spotifyAlbumId) { mutableStateOf(SpotifySync.isAlbumSaved(spotifyAlbumId) == true) }
    var albumSavePending by remember(spotifyAlbumId) { mutableStateOf(false) }
    val toggleSaved: () -> Unit = toggle@{
        // The mark changes only after Spotify confirms the change.
        if (albumSavePending) return@toggle
        if (spotifyAlbumId.isBlank()) {
            com.music.spotui.update.AppNotice.show(Lang.t("This album is still loading. Try again in a moment."), com.music.spotui.update.AppNoticeKind.WARNING)
            return@toggle
        }
        val target = !isAlbumLiked
        albumSavePending = true
        val entry = com.music.spotui.data.entity.LibraryEntry(
            spotifyId = spotifyAlbumId,
            name = albumName,
            subtitle = "Album • " + album.artists,
            coverUri = album.coverUri,
            isPlaylist = false,
            artists = album.artists,
        )
        SpotifySync.setAlbumSaved(context, entry, target) { ok ->
            albumSavePending = false
            if (ok) {
                isAlbumLiked = target
                if (target) {
                    com.music.spotui.update.AppNotice.show(Lang.t("Added to Library"), com.music.spotui.update.AppNoticeKind.LIKED)
                } else {
                    com.music.spotui.update.AppNotice.show(Lang.t("Removed from Library"), com.music.spotui.update.AppNoticeKind.DELETED)
                }
            } else {
                com.music.spotui.update.AppNotice.show(Lang.t("Couldn't update your Spotify library. Try again."), com.music.spotui.update.AppNoticeKind.ERROR)
            }
        }
    }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    val paletteState = remember(album.coverUri) {
        mutableStateOf(CoverPaletteColors(AppBackground, ZiroSurfaceSoft, ZiroRed))
    }
    LaunchedEffect(album.coverUri) {
        if (album.coverUri.isNotBlank()) {
            Palette().extractCoverPalette(context, album.coverUri) { colors -> paletteState.value = colors }
        }
    }

    val queryState = rememberSaveable { mutableStateOf("") }
    val query = queryState.value
    val shown: List<SongsModel> = remember(albumSongs, query) {
        if (query.isBlank()) {
            albumSongs
        } else {
            albumSongs.filter { it.title.contains(query, ignoreCase = true) || it.singer.contains(query, ignoreCase = true) }
        }
    }

    val playing = albumSongs.any { PlaybackTransitionGuard.isCurrent(it, albumViewModel.currentSongId.value) } &&
        albumViewModel.currentSongPlayingState.value
    val durationText = playlistDurationText(albumSongs)
    val year = details?.year?.takeIf { it.isNotEmpty() } ?: AlbumDetails.yearOf(album.time)
    val kind = Lang.t(AlbumDetails.kindLabel(album.type))

    val createdState = rememberSaveable(sortId, saver = LazyListState.Saver) { LazyListState() }
    val listState = PlaybackPlaylistTop.state(createdState, currentComposer, sortId) as LazyListState
    val findReveal = rememberFindBarReveal(listState, queryState)

    val shuffleState = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val onShuffleModeChange: (SpotifyShuffleMode) -> Unit = { mode ->
        SpotifyWebPlayer.setSpotifyShuffleMode(mode)
        shuffleState.value = mode
    }
    val downloadAction: () -> Unit = { DownloadPanel.show(context, albumSongs, savedIds, title = albumName) }
    val playAction: () -> Unit = {
        val current = albumSongs.any { PlaybackTransitionGuard.isCurrent(it, albumViewModel.currentSongId.value) }
        if (current) albumViewModel.updateQueue(albumSongs)
        if (current && albumViewModel.currentSongPlayingState.value) {
            albumViewModel.setPlaying(false)
        } else if (current) {
            albumViewModel.setPlaying(true)
        } else if (albumSongs.isNotEmpty()) {
            albumViewModel.updateQueue(albumSongs)
            val start = PlaybackTransitionGuard.startIndex(albumSongs, skipUnavailable).coerceAtLeast(0)
            val first = albumSongs[start]
            albumViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, start, albumName)
            SongPlayer.playSong(first.url, context)
            NativePrefetch.row(first)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        // The top-row hold refers back to this screen; it is released when the screen leaves.
        DisposableEffect(listState) { onDispose { PlaybackPlaylistTop.release(listState) } }
        val collapse = rememberPlaylistCollapse(listState, "playlist-header")
        PrefetchPlaylistRows(listState, shown, headerRows = 2)
        PreloadTrackRowArtwork(listState, shown, headerRows = 2)

        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = PaddingValues(bottom = bottomChromeInset()),
        ) {
                val scope = this
                PlaybackPlaylistUi.enter(queryState, paletteState)

                scope.playlistFindBarItem(
                    reveal = findReveal,
                    queryState = queryState,
                    paletteState = paletteState,
                    album = true,
                )

                // The same key as a playlist header, which the top bar follows.
                scope.item(key = "playlist-header") {
                    androidx.compose.runtime.CompositionLocalProvider(
                        com.music.spotui.ui.components.LocalQueueAllSongs provides { albumSongs },
                    ) {
                        AlbumHeader(
                            album = album,
                            firstSong = albumSongs.firstOrNull(),
                            palette = paletteState.value,
                            facts = listOf(kind, year, AlbumDetails.summary(albumSongs.size, albumSongs.sumOf { it.durationMs.toLong() }))
                                .filter { it.isNotBlank() }.joinToString(" • "),
                            downloaded = downloadedState.value,
                            playing = playing,
                            saved = isAlbumLiked,
                            savePending = albumSavePending,
                            onSave = toggleSaved,
                            onBack = { navController.navigateUp() },
                            onDownload = downloadAction,
                            onShuffleModeChange = onShuffleModeChange,
                            shuffleMode = shuffleState.value,
                            onPlay = playAction,
                            sortLabel = sort.label(),
                            onSort = { sortSheetOpen = true },
                            collapse = collapse,
                        )
                    }
                }

                if (shown.isEmpty() && query.isNotBlank()) {
                    scope.item(key = "no-album-results") {
                        Text(
                            text = "No songs match ‘$query’",
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }

                scope.items(count = shown.size, key = { index -> playlistSongRowKey(index, shown[index]) }) { index ->
                    val song = shown[index]
                    TrackListRow(
                        index = index,
                        song = song,
                        isCurrent = PlaybackTransitionGuard.isCurrent(song, albumViewModel.currentSongId.value),
                        playing = albumViewModel.currentSongPlayingState.value,
                        showSavedIn = true,
                        isDownloaded = savedIds?.contains(song.id) == true,
                        offlineUnavailable = song.id in offlineUnavailableState.value,
                        onPlay = {
                            val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable)
                            if (target != null) {
                                val picked = shown[target]
                                albumViewModel.updateQueue(shown)
                                albumViewModel.updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, target, albumName)
                                SongPlayer.playSong(picked.url, context)
                                NativePrefetch.row(picked)
                            }
                        },
                        onQueue = { playerViewModel.addToQueue(song) },
                        onRestart = {
                            val fullIndex = albumSongs.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: index
                            albumViewModel.updateQueue(albumSongs)
                            albumViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, fullIndex, albumName)
                            SongPlayer.playSong(song.url, context)
                            NativePrefetch.row(song)
                        },
                        onMenu = { menuSong = song },
                    )
                }

                if (albumSongs.isNotEmpty() && query.isBlank()) {
                    scope.item(key = "album-footer") {
                        AlbumFooter(details, albumSongs)
                        Spacer(modifier = Modifier.height(40.dp))
                    }
                }
        }
        PlaylistTopBar(
            collapse = collapse,
            title = albumName,
            palette = paletteState.value,
            playing = playing,
            onBack = { navController.navigateUp() },
            onPlay = playAction.takeIf { albumSongs.isNotEmpty() },
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
        }
    }
}

/**
 * The album header in the playlist header's layout: back control, cover, title, the artist with
 * an initial avatar, the facts line ("Album • 2019 • 12 songs, 45 min") and the shared action row
 * with the library control in front.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun AlbumHeader(
    album: AlbumsModel,
    firstSong: SongsModel?,
    palette: CoverPaletteColors,
    facts: String,
    downloaded: Boolean,
    playing: Boolean,
    saved: Boolean,
    savePending: Boolean,
    onSave: () -> Unit,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    sortLabel: String,
    onSort: () -> Unit,
    collapse: PlaylistCollapse? = null,
) {
    Column(
        modifier = (PlaybackPlaylistUi.hero(
            LookUi.bgd(Modifier.fillMaxWidth(), AppBackground.value.toLong(), null, 2, null),
            palette,
        ) as Modifier).collapseHeader(collapse),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopStart,
        ) {
            PlaylistAmbience(palette = palette)
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                PlaylistBackRow(collapse, onBack)
                Spacer(modifier = Modifier.height(8.dp))
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    GlideImage(
                        model = album.coverUri,
                        contentDescription = null,
                        modifier = Modifier.size(248.dp).collapsingCover(collapse).clip(LookUi.round(7f)),
                        contentScale = ContentScale.Crop,
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    )
                }
                Text(
                    text = album.name,
                    modifier = Modifier.padding(start = 20.dp, top = 22.dp, end = 20.dp)
                        .collapsingTitle(collapse),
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 20.dp, top = 2.dp, end = 20.dp),
            ) {
                PlaylistOwnerAvatars(ownerImageUri = "", artists = album.artists, collaborative = false)
                Text(
                    text = album.artists.ifBlank { firstSong?.singer.orEmpty() },
                    modifier = PlaybackArtists.singer(firstSong, Modifier.padding(start = 9.dp)) as Modifier,
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = facts,
                modifier = Modifier.padding(start = 20.dp, top = 13.dp, end = 20.dp),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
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
                downloadDescription = "Download album",
                collapse = collapse,
                leading = {
                    Icon(
                        painter = painterResource(id = if (saved) R.drawable.added else R.drawable.ic_add),
                        contentDescription = if (saved) "Remove from Library" else "Add to Library",
                        tint = if (saved) Color(AppPalette.toArgb()) else ZiroTextSecondary,
                        modifier = Modifier
                            .size(30.dp)
                            .graphicsLayer { alpha = if (savePending) 0.4f else 1f }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onSave,
                            ),
                    )
                },
            )
        }
    }
}

/**
 * The lines under an album's songs, as on the official album page: the release date written
 * out, the number of songs and their total length, then the label and copyright lines. Lines
 * the catalog does not state are left out.
 */
@Composable
private fun AlbumFooter(details: AlbumDetails?, songs: List<SongsModel>) {
    val date = remember(details) { details?.dateText().orEmpty() }
    val summary = remember(songs) { AlbumDetails.summary(songs.size, songs.sumOf { it.durationMs.toLong() }) }
    val credits = remember(details) { details?.creditLines().orEmpty() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 22.dp),
    ) {
        if (date.isNotEmpty()) {
            Text(
                text = date,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = summary,
            color = Color.Gray,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (credits.isNotEmpty()) {
            Spacer(modifier = Modifier.height(14.dp))
            credits.forEach { line ->
                Text(
                    text = line,
                    color = Color.Gray,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
        }
    }
}
