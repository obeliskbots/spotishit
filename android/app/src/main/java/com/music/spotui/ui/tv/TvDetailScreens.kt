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

@file:OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import java.text.NumberFormat

/**
 * Split 2-column TV detail screens modeled on Screenshot 3 for Liked Songs, Playlists, Albums, and
 * Artists:
 * - Left pane (~34% width): Large artwork, title, owner/meta line, circular Shuffle and Accent Play buttons.
 * - Right pane (~66% width): Spacious focusable track list with white focus border on art, `[E]`
 *   badge, `Phone` badge for tracks downloaded on the paired phone, saved checkmark, and `...` menu.
 */

@Composable
fun TvLikedSongsScreen(
    likedSongsViewModel: LikedSongsViewModel,
    playerViewModel: PlayerViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
) {
    val context = LocalContext.current
    val songsResp by likedSongsViewModel.songs.collectAsState()

    LaunchedEffect(Unit) {
        likedSongsViewModel.refresh()
    }

    val songs = remember(songsResp) {
        PlaybackTransitionGuard.withoutBlankRows((songsResp as? Response.Success)?.data.orEmpty())
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = "Liked Songs",
        ownerName = account.name.ifBlank { "Your Library" },
        ownerAvatar = account.imageUrl,
        subtitle = "Playlist • ${songs.size} songs",
        coverUri = "",
        backdropKey = TvBackdropKey.Liked,
        isLikedTile = true,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        account = account,
        nowPlayingTitle = nowPlayingTitle,
        nowPlayingArtist = nowPlayingArtist,
        nowPlayingCover = nowPlayingCover,
        isPlaying = isPlaying,
        currentSongId = playerViewModel.currentSongId.value,
        phoneOnline = phoneOnline,
        onOpenNowPlaying = onOpenNowPlaying,
        onSelectHome = onSelectHome,
        onSelectSearch = onSelectSearch,
        onSelectLibrary = onSelectLibrary,
        onOpenSettings = onOpenSettings,
        onPlayAll = {
            val first = likedSongsViewModel.startOrdered(songs) ?: return@TvCollectionDetailScaffold
            likedSongsViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onShuffleAll = {
            val first = likedSongsViewModel.startShuffled(songs) ?: return@TvCollectionDetailScaffold
            likedSongsViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onPlayIndex = { index ->
            val song = songs.getOrNull(index) ?: return@TvCollectionDetailScaffold
            likedSongsViewModel.updateQueue(songs)
            likedSongsViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context)
        },
        playerViewModel = playerViewModel,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
    )
}

@Composable
fun TvPlaylistScreen(
    playlistId: String,
    initialName: String,
    playlistViewModel: PlaylistViewModel,
    playerViewModel: PlayerViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
) {
    val context = LocalContext.current
    val playlistResp by playlistViewModel.playlist.collectAsState()
    val songsResp by playlistViewModel.songs.collectAsState()

    LaunchedEffect(playlistId) {
        playlistViewModel.preparePlaylist(playlistId)
        playlistViewModel.loadPlaylist(playlistId)
    }

    val header = (playlistResp as? Response.Success)?.data
    val songs = remember(songsResp) {
        PlaybackTransitionGuard.withoutBlankRows((songsResp as? Response.Success)?.data.orEmpty())
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = header?.name?.ifBlank { initialName } ?: initialName.ifBlank { "Playlist" },
        ownerName = header?.artists?.ifBlank { "Playlist" } ?: "Playlist",
        ownerAvatar = header?.ownerImageUri.orEmpty(),
        subtitle = "Playlist • ${songs.size} songs",
        coverUri = header?.coverUri.orEmpty().ifBlank { songs.firstOrNull()?.coverUri.orEmpty() },
        backdropKey = TvBackdropKey.Playlist(playlistId),
        isLikedTile = false,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        account = account,
        nowPlayingTitle = nowPlayingTitle,
        nowPlayingArtist = nowPlayingArtist,
        nowPlayingCover = nowPlayingCover,
        isPlaying = isPlaying,
        currentSongId = playerViewModel.currentSongId.value,
        phoneOnline = phoneOnline,
        onOpenNowPlaying = onOpenNowPlaying,
        onSelectHome = onSelectHome,
        onSelectSearch = onSelectSearch,
        onSelectLibrary = onSelectLibrary,
        onOpenSettings = onOpenSettings,
        onPlayAll = {
            val first = playlistViewModel.startOrdered(songs) ?: return@TvCollectionDetailScaffold
            playlistViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onShuffleAll = {
            val first = playlistViewModel.startShuffled(songs) ?: return@TvCollectionDetailScaffold
            playlistViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onPlayIndex = { index ->
            val song = songs.getOrNull(index) ?: return@TvCollectionDetailScaffold
            playlistViewModel.updateQueue(songs)
            playlistViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context)
        },
        playerViewModel = playerViewModel,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
    )
}

@Composable
fun TvAlbumScreen(
    albumName: String,
    artistName: String,
    albumViewModel: AlbumViewModel,
    playerViewModel: PlayerViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
) {
    val context = LocalContext.current
    val songsResp by albumViewModel.songs.collectAsState()

    LaunchedEffect(albumName, artistName) {
        albumViewModel.loadAlbumSongs(albumName, artistName)
    }

    val songs = remember(songsResp) {
        PlaybackTransitionGuard.withoutBlankRows((songsResp as? Response.Success)?.data.orEmpty())
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = albumName,
        ownerName = artistName.ifBlank { songs.firstOrNull()?.singer.orEmpty() },
        ownerAvatar = "",
        subtitle = "Album • ${songs.size} songs",
        coverUri = songs.firstOrNull()?.coverUri.orEmpty(),
        backdropKey = TvBackdropKey.forArtistLine(artistName.ifBlank { songs.firstOrNull()?.singer.orEmpty() }),
        isLikedTile = false,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        account = account,
        nowPlayingTitle = nowPlayingTitle,
        nowPlayingArtist = nowPlayingArtist,
        nowPlayingCover = nowPlayingCover,
        isPlaying = isPlaying,
        currentSongId = playerViewModel.currentSongId.value,
        phoneOnline = phoneOnline,
        onOpenNowPlaying = onOpenNowPlaying,
        onSelectHome = onSelectHome,
        onSelectSearch = onSelectSearch,
        onSelectLibrary = onSelectLibrary,
        onOpenSettings = onOpenSettings,
        onPlayAll = {
            if (songs.isEmpty()) return@TvCollectionDetailScaffold
            albumViewModel.updateQueue(songs)
            val first = songs.first()
            albumViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onShuffleAll = {
            val first = albumViewModel.startShuffled(songs) ?: return@TvCollectionDetailScaffold
            albumViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onPlayIndex = { index ->
            val song = songs.getOrNull(index) ?: return@TvCollectionDetailScaffold
            albumViewModel.updateQueue(songs)
            albumViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context)
        },
        playerViewModel = playerViewModel,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
    )
}

@Composable
fun TvArtistScreen(
    artistName: String,
    artistId: String,
    artistViewModel: ArtistViewModel,
    playerViewModel: PlayerViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
) {
    val context = LocalContext.current
    val overviewResp by artistViewModel.overview.collectAsState()
    val songsResp by artistViewModel.songs.collectAsState()

    LaunchedEffect(artistName, artistId) {
        artistViewModel.loadArtistOverview(artistName, artistId)
    }

    val overview = (overviewResp as? Response.Success)?.data
    val songs = remember(overview, songsResp) {
        val raw = overview?.topTracks?.map { it.song }
            ?.takeIf { it.isNotEmpty() }
            ?: (songsResp as? Response.Success)?.data.orEmpty()
        PlaybackTransitionGuard.withoutBlankRows(raw)
    }
    val releases: List<AlbumsModel> = overview?.popularReleases.orEmpty()
    val listenersText = overview?.monthlyListeners?.let { count ->
        "${NumberFormat.getIntegerInstance().format(count)} monthly listeners"
    } ?: "Artist"

    TvCollectionDetailScaffold(
        title = overview?.name?.ifBlank { artistName } ?: artistName,
        ownerName = listenersText,
        ownerAvatar = "",
        subtitle = if (songs.isNotEmpty()) "Popular • ${songs.size} tracks" else "Artist",
        coverUri = overview?.avatarImage.orEmpty().ifBlank { overview?.headerImage.orEmpty() },
        backdropOverride = overview?.headerImage.orEmpty().ifBlank { overview?.avatarImage.orEmpty() },
        backdropKey = TvBackdropKey.Artist(overview?.id.orEmpty().ifBlank { artistId }, artistName),
        isLikedTile = false,
        isCircularArt = true,
        loading = overviewResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        extraReleases = releases,
        account = account,
        nowPlayingTitle = nowPlayingTitle,
        nowPlayingArtist = nowPlayingArtist,
        nowPlayingCover = nowPlayingCover,
        isPlaying = isPlaying,
        currentSongId = playerViewModel.currentSongId.value,
        phoneOnline = phoneOnline,
        onOpenNowPlaying = onOpenNowPlaying,
        onSelectHome = onSelectHome,
        onSelectSearch = onSelectSearch,
        onSelectLibrary = onSelectLibrary,
        onOpenSettings = onOpenSettings,
        onPlayAll = {
            if (songs.isEmpty()) return@TvCollectionDetailScaffold
            artistViewModel.updateQueue(songs)
            val first = songs.first()
            artistViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onShuffleAll = {
            if (songs.isEmpty()) return@TvCollectionDetailScaffold
            val shuffled = songs.shuffled()
            artistViewModel.updateQueue(shuffled)
            val first = shuffled.first()
            artistViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(first.url, context)
        },
        onPlayIndex = { index ->
            val song = songs.getOrNull(index) ?: return@TvCollectionDetailScaffold
            artistViewModel.updateQueue(songs)
            artistViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context)
        },
        playerViewModel = playerViewModel,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
    )
}

@Composable
private fun TvCollectionDetailScaffold(
    title: String,
    ownerName: String,
    ownerAvatar: String,
    subtitle: String,
    coverUri: String,
    backdropOverride: String = "",
    backdropKey: TvBackdropKey? = null,
    isLikedTile: Boolean,
    isCircularArt: Boolean,
    loading: Boolean,
    songs: List<SongsModel>,
    extraReleases: List<AlbumsModel> = emptyList(),
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    currentSongId: Int,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    playerViewModel: PlayerViewModel,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    // The page is tinted with its own artwork's colours (as Now Playing and the lyrics are)
    // rather than showing a photo, so the list stays readable and nothing loads while scrolling.
    // Liked Songs, which has no artwork, uses its first track's cover.
    val ambienceCover = coverUri.ifBlank { backdropOverride }.ifBlank { songs.firstOrNull()?.coverUri.orEmpty() }
    var optionsSong by remember { mutableStateOf<SongsModel?>(null) }
    // Detail pages open with the Play button focused.
    val playFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // Right from the Play button goes to the track that had the focus last (the first track the
    // first time), and Left from any track returns to the Play button.
    val trackFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var lastTrackIndex by remember { mutableIntStateOf(0) }
    // When the focus rests on a track, the paired phone gets that track ready (its source resolved
    // and its start read) and caches the starts of the rows below, so pressing play starts at once.
    LaunchedEffect(lastTrackIndex, songs) {
        if (songs.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(700L)
        com.music.spotui.tvsync.PhoneStreamClient.prepareNext(context, songs.getOrNull(lastTrackIndex))
        com.music.spotui.tvsync.PhoneStreamClient.hint(context, "visible", songs.drop(lastTrackIndex).take(8))
    }
    val focusScope = androidx.compose.runtime.rememberCoroutineScope()
    fun focusLastTrack() {
        focusScope.launch {
            val target = lastTrackIndex.coerceIn(0, (songs.size - 1).coerceAtLeast(0))
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
            if (!visible) listState.scrollToItem((target - 2).coerceAtLeast(0))
            androidx.compose.runtime.withFrameNanos { }
            runCatching { trackFocus.requestFocus() }
        }
    }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }
    var likeRevision by remember { mutableIntStateOf(0) }
    val phoneDownloads by PhoneDownloadCatalog.entries.collectAsState()

    val isActiveCollectionPlaying = isPlaying && songs.any { it.id == currentSongId }

    TvCoverAmbience(coverUri = ambienceCover) {
        Column(modifier = Modifier.fillMaxSize()) {
            TvTopBar(
                activeTab = TvTopTab.NONE,
                nowPlayingTitle = nowPlayingTitle,
                nowPlayingArtist = nowPlayingArtist,
                nowPlayingCover = nowPlayingCover,
                isPlaying = isPlaying,
                account = account,
                phoneOnline = phoneOnline,
                onOpenNowPlaying = onOpenNowPlaying,
                onSelectHome = onSelectHome,
                onSelectSearch = onSelectSearch,
                onSelectLibrary = onSelectLibrary,
                onOpenSettings = onOpenSettings,
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 36.dp),
            ) {
                // Left fixed hero pane (matching Screenshot 3)
                Column(
                    modifier = Modifier
                        .weight(0.34f)
                        .fillMaxHeight()
                        .padding(end = 28.dp, top = 20.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    val artShape = if (isCircularArt) CircleShape else RoundedCornerShape(14.dp)
                    Box(modifier = Modifier.size(196.dp).align(Alignment.CenterHorizontally)) {
                        if (isLikedTile) {
                            TvLikedTile(modifier = Modifier.fillMaxSize(), iconSize = 72.dp, shape = artShape)
                        } else {
                            TvImage(model = coverUri, size = 196.dp, shape = artShape, contentDescription = title, modifier = Modifier.fillMaxSize())
                        }
                    }

                    Spacer(Modifier.height(22.dp))
                    // Long names get a smaller size and at most two lines instead of overflowing.
                    val titleSize = when {
                        title.length <= 18 -> 30.sp
                        title.length <= 32 -> 25.sp
                        else -> 21.sp
                    }
                    Text(
                        text = title,
                        fontFamily = AppTitle,
                        color = Color.White,
                        fontSize = titleSize,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = titleSize * 1.1f,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ownerAvatar.isNotBlank()) {
                            TvImage(model = ownerAvatar, size = 22.dp, shape = CircleShape, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = ownerName,
                            color = Color.White.copy(alpha = 0.90f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(24.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvFocusCircleButton(
                            onClick = onShuffleAll,
                            size = 48.dp,
                            containerColor = Color.White.copy(alpha = 0.16f),
                            focusedContainerColor = Color.White,
                        ) { tint, _ ->
                            Icon(
                                painter = painterResource(id = R.drawable.ic_player_shuffle),
                                contentDescription = "Shuffle",
                                tint = tint,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        TvFocusCircleButton(
                            modifier = Modifier
                                .focusRequester(playFocus)
                                .onPreviewKeyEvent { event ->
                                    if (songs.isNotEmpty() &&
                                        event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                                        event.key == androidx.compose.ui.input.key.Key.DirectionRight
                                    ) {
                                        focusLastTrack()
                                        true
                                    } else {
                                        false
                                    }
                                },
                            onClick = {
                                when {
                                    isActiveCollectionPlaying -> SongPlayer.pause()
                                    // A paused track from this list resumes where it stopped.
                                    songs.any { it.id == currentSongId } -> SongPlayer.play()
                                    else -> onPlayAll()
                                }
                            },
                            size = 62.dp,
                            containerColor = AppPalette,
                            // Focus shows as a brighter, larger button, without a separate ring.
                            focusedContainerColor = androidx.compose.ui.graphics.lerp(AppPalette, Color.White, 0.22f),
                            contentColor = ZiroBackground,
                            focusedContentColor = ZiroBackground,
                            ringColor = Color.Transparent,
                        ) { tint, _ ->
                            Icon(
                                imageVector = if (isActiveCollectionPlaying) TvIcons.Pause else TvIcons.Play,
                                contentDescription = if (isActiveCollectionPlaying) "Pause" else "Play",
                                tint = tint,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                }

                // Right scrollable track list (matching Screenshot 3)
                Box(
                    modifier = Modifier
                        .weight(0.66f)
                        .fillMaxHeight()
                        .padding(top = 6.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            color = AppPalette,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else if (songs.isEmpty()) {
                        Text(
                            text = "No tracks to show yet",
                            color = ZiroTextSecondary,
                            fontSize = 16.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(top = 6.dp, bottom = 42.dp, end = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(songs, key = { idx, s -> "tr:$idx:${s.id}:${s.url}" }) { index, song ->
                                val isCurrent = song.id == currentSongId
                                val isLiked = remember(song.id, likeRevision) {
                                    tvIsLiked(context, song)
                                }
                                val onPhone = remember(song.id, phoneDownloads) {
                                    PhoneDownloadCatalog.hasTrack(song)
                                }
                                TvTrackRow(
                                    song = song,
                                    isCurrent = isCurrent,
                                    isPlaying = isPlaying,
                                    isLiked = isLiked,
                                    availableOnPhone = onPhone,
                                    focusRequester = if (index == lastTrackIndex) trackFocus else null,
                                    leftTarget = playFocus,
                                    onFocused = { lastTrackIndex = index },
                                    onPlay = { onPlayIndex(index) },
                                    onOptions = { optionsSong = song },
                                )
                            }

                            if (extraReleases.isNotEmpty()) {
                                item(key = "artist_discography") {
                                    Column(modifier = Modifier.padding(top = 24.dp)) {
                                        Text(
                                            text = "Discography",
                                            color = Color.White,
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(bottom = 12.dp),
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            items(extraReleases, key = { "${it.name}:${it.coverUri}" }) { rel ->
                                                TvHomeCarouselCard(
                                                    title = rel.name,
                                                    subtitle = rel.artists.ifBlank { "Release" },
                                                    imageUrl = rel.coverUri,
                                                    circular = false,
                                                    onFocused = {},
                                                    onClick = { onOpenAlbum(rel.name, rel.artists.ifBlank { title }) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                    }
                }
            }
        }
    }

    optionsSong?.let { song ->
        val liked = tvIsLiked(context, song)
        TvTrackOptionsDialog(
            song = song,
            liked = liked,
            onDismiss = { optionsSong = null },
            onPlayNext = {
                playerViewModel.playNext(song)
                optionsSong = null
            },
            onAddToQueue = {
                playerViewModel.addToQueue(song)
                optionsSong = null
            },
            onToggleLike = {
                SpotifySync.setLiked(context, song.id, song.spotifyTrackId, !liked) { ok ->
                    if (ok) likeRevision++
                }
                optionsSong = null
            },
            onGoToArtist = {
                optionsSong = null
                onOpenArtist(song.singer.substringBefore(',').trim(), "")
            },
            onGoToAlbum = {
                optionsSong = null
                if (song.album.isNotBlank()) onOpenAlbum(song.album, song.singer)
            },
        )
    }
}

@Composable
private fun TvTrackRow(
    song: SongsModel,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLiked: Boolean,
    availableOnPhone: Boolean,
    onFocused: () -> Unit,
    onPlay: () -> Unit,
    onOptions: () -> Unit,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    leftTarget: androidx.compose.ui.focus.FocusRequester? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvFocusableSurface(
            onClick = onPlay,
            shape = RoundedCornerShape(12.dp),
            containerColor = if (isCurrent) AppPalette.copy(alpha = 0.14f) else Color.Transparent,
            focusedContainerColor = Color.White.copy(alpha = 0.20f),
            focusedBorderColor = Color.White.copy(alpha = 0.55f),
            unfocusedBorderColor = Color.Transparent,
            focusedScale = 1.012f,
            onFocused = onFocused,
            modifier = Modifier
                .weight(1f)
                .height(68.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .then(if (leftTarget != null) Modifier.focusProperties { left = leftTarget } else Modifier),
        ) { focused ->
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvImage(
                    model = song.coverUri,
                    size = 52.dp,
                    shape = RoundedCornerShape(6.dp),
                    contentDescription = song.title,
                    modifier = Modifier.size(52.dp),
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        color = if (isCurrent) AppPalette else Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (song.explicit) {
                            TvExplicitBadge()
                        }
                        Text(
                            text = song.singer,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (availableOnPhone) {
                    Spacer(Modifier.width(10.dp))
                    TvPhoneStreamBadge("Phone")
                }
                if (isCurrent) {
                    Spacer(Modifier.width(12.dp))
                    TvAnimatedEqualizer(playing = isPlaying, color = AppPalette)
                }
                if (isLiked) {
                    Spacer(Modifier.width(14.dp))
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(AppPalette),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = TvIcons.Check,
                            contentDescription = "Saved",
                            tint = ZiroBackground,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
        }

        Spacer(Modifier.width(6.dp))
        TvFocusCircleButton(
            onClick = onOptions,
            size = 38.dp,
            containerColor = Color.Transparent,
            focusedContainerColor = Color.White.copy(alpha = 0.22f),
            contentColor = Color.White.copy(alpha = 0.7f),
            focusedContentColor = Color.White,
        ) { tint, _ ->
            Icon(TvIcons.More, contentDescription = "Track options", tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TvTrackOptionsDialog(
    song: SongsModel,
    liked: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleLike: () -> Unit,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(ZiroSurface)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvImage(model = song.coverUri, size = 52.dp, shape = RoundedCornerShape(8.dp), modifier = Modifier.size(52.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(song.title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.singer, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(4.dp))
            TvDialogActionRow(if (liked) "Remove from Liked Songs" else "Save to Liked Songs", onToggleLike)
            TvDialogActionRow("Play next", onPlayNext)
            TvDialogActionRow("Add to queue", onAddToQueue)
            TvDialogActionRow("Go to artist", onGoToArtist)
            if (song.album.isNotBlank()) {
                TvDialogActionRow("Go to album", onGoToAlbum)
            }
            TvDialogActionRow("Close", onDismiss)
        }
    }
}

@Composable
internal fun TvDialogActionRow(label: String, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        containerColor = ZiroSurfaceRaised.copy(alpha = 0.65f),
        focusedContainerColor = AppPalette,
        focusedBorderColor = Color.White,
        focusedScale = 1.02f,
        modifier = Modifier.fillMaxWidth(),
    ) { focused ->
        Text(
            text = label,
            color = if (focused) ZiroBackground else ZiroTextPrimary,
            fontSize = 15.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/**
 * Whether [song] is in Liked Songs, as the TV shows it. The local like record is keyed by a
 * numeric song id and can keep a song that was unliked on another device until the next full
 * library refresh; the TV therefore also requires the track to be in the loaded Liked Songs list,
 * or to have been liked here recently (confirmed by Spotify), before it shows the check mark.
 */
internal fun tvIsLiked(context: android.content.Context, song: SongsModel?): Boolean {
    if (song == null || song.id <= 0) return false
    if (!isSongLiked(context, song.id.toString())) return false
    val trackId = song.spotifyTrackId.trim()
    if (trackId.isEmpty()) return true
    val liked = com.music.spotui.data.api.Api.HomeCache.likedSongs ?: return true
    if (liked.any { it.spotifyTrackId == trackId }) return true
    val account = runCatching { com.music.spotui.data.api.Api.HomeCache.accountCacheKey(context) }.getOrDefault("")
    if (account.isBlank()) return false
    val recent = com.music.spotui.data.preferences.ConfirmedLikeStore.load(context, account, System.currentTimeMillis())
    return recent.values.any { it.trackId == trackId && it.saved }
}
