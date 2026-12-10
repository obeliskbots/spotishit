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

package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.TvPairingServer
import com.music.spotui.tvsync.TvRemote
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.screens.SpotifyLoginScreen
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Navigation destinations within the Spotishit TV 10-foot interface. */
sealed class TvDestination {
    data class Pairing(val allowCancel: Boolean = false) : TvDestination()
    object ManualLogin : TvDestination()
    object Home : TvDestination()
    object Search : TvDestination()
    object Library : TvDestination()
    object LikedSongs : TvDestination()
    data class Playlist(val id: String, val name: String) : TvDestination()
    data class Album(val name: String, val artist: String) : TvDestination()
    data class Artist(val name: String, val id: String) : TvDestination()
    data class Category(val genre: String, val title: String) : TvDestination()
    object NowPlaying : TvDestination()
    object Settings : TvDestination()
}

/**
 * Root Compose shell for the Spotishit TV build.
 *
 * Observes [TvSyncStore.themeRevision] so theme and look updates pushed from Spotishit Mobile
 * repaint every screen immediately, restores the last playback session, starts [TvPairingServer]
 * to listen for live push updates, and refreshes the paired phone's download index in the
 * background for local Wi-Fi playback.
 */
@Composable
fun TvApp() {
    val context = LocalContext.current
    remember { TvPerf.init(context) }
    val themeRevision by TvSyncStore.themeRevision.collectAsState()
    val phoneOnline by TvSyncStore.phoneOnline.collectAsState()

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val homeViewModel: HomeViewModel = hiltViewModel()
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val likedSongsViewModel: LikedSongsViewModel = hiltViewModel()
    val playlistViewModel: PlaylistViewModel = hiltViewModel()
    val albumViewModel: AlbumViewModel = hiltViewModel()
    val artistViewModel: ArtistViewModel = hiltViewModel()
    val searchViewModel: SearchViewModel = hiltViewModel()
    val lyricsViewModel: LyricsViewModel = hiltViewModel()
    val categoryViewModel: com.music.spotui.ui.viewmodel.CategoryViewModel = hiltViewModel()

    val signedInInitially = remember { SpotifySession.spDc(context).isNotBlank() }
    val backStack = remember {
        mutableStateListOf<TvDestination>(
            if (signedInInitially) TvDestination.Home else TvDestination.Pairing(allowCancel = false),
        )
    }
    var playingFromContext by remember { mutableStateOf("") }

    fun navigateTo(dest: TvDestination) {
        if (backStack.lastOrNull() == dest) return
        if (dest == TvDestination.Home || dest == TvDestination.Search || dest == TvDestination.Library) {
            backStack.clear()
            backStack.add(dest)
        } else {
            backStack.add(dest)
        }
    }

    fun popBack() {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    BackHandler(enabled = backStack.size > 1) {
        popBack()
    }

    // Lets the paired phone control playback and start tracks on this TV (see TvRemote).
    DisposableEffect(playerViewModel) {
        TvRemote.controller = object : TvRemote.Controller {
            override fun next() = playerViewModel.playNextSongs(playerViewModel.queue.value, context)
            override fun previous() = playerViewModel.playPreviousSong(playerViewModel.queue.value, context)
            override fun setShuffle(on: Boolean) {
                com.music.spotui.play.LocalShuffle.set(if (on) "shuffle" else "off")
            }
            override fun setRepeat(on: Boolean) = playerViewModel.updateRepeatState(on)
            override fun playQueue(songs: List<SongsModel>, index: Int, contextName: String) {
                val song = songs.getOrNull(index) ?: return
                playingFromContext = contextName
                playerViewModel.updateQueue(songs)
                playerViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
                SongPlayer.markNextPlayOrigin("user")
                SongPlayer.playSong(song.url, context)
            }
            override fun snapshot(): TvRemote.Snapshot {
                val queue = playerViewModel.queue.value
                val id = playerViewModel.currentSongId.value
                return TvRemote.Snapshot(
                    title = playerViewModel.currentSongTitle.value,
                    artist = playerViewModel.currentSongSinger.value,
                    album = playerViewModel.currentSongAlbum.value,
                    coverUri = playerViewModel.currentSongCoverUri.value,
                    spotifyTrackId = queue.firstOrNull { it.id == id }?.spotifyTrackId.orEmpty(),
                    playing = playerViewModel.currentSongPlayingState.value,
                    shuffle = playerViewModel.shuffleState.value,
                    repeat = playerViewModel.repeatState.value,
                    queueSize = queue.size,
                )
            }
            override fun openNowPlaying() = navigateTo(TvDestination.NowPlaying)
        }
        onDispose { TvRemote.controller = null }
    }

    // The paired phone shows this TV as its playback device and controls it (see TvPhoneLink).
    LaunchedEffect(playerViewModel) {
        androidx.compose.runtime.snapshotFlow {
            playerViewModel.currentSongId.value to playerViewModel.currentSongPlayingState.value
        }.collect { com.music.spotui.tvsync.TvPhoneLink.stateChanged(context) }
    }

    // The phone's list of downloads and cached copies changes as the phone plays music, so it is
    // fetched again every minute while the TV interface runs (one small request).
    LaunchedEffect(Unit) {
        while (true) {
            // While the phone cannot be reached it is looked for more often, so the TV reconnects
            // soon after the phone is back on the Wi-Fi.
            kotlinx.coroutines.delay(if (TvSyncStore.phoneOnline.value) 60_000L else 20_000L)
            withContext(Dispatchers.IO) {
                runCatching { PhoneDownloadCatalog.refreshFromPhone(context, force = false) }
            }
        }
    }

    // Boot TV sync receiver, hydrate paired phone download catalog, and restore last playback.
    LaunchedEffect(Unit) {
        TvPairingServer.ensureStarted(context)
        TvSyncStore.pairedPhone(context)
        PhoneDownloadCatalog.hydrate(context)
        withContext(Dispatchers.IO) {
            PhoneDownloadCatalog.refreshFromPhone(context, force = false)
        }
        if (playerViewModel.currentSongTitle.value.isBlank()) {
            loadLastPlaybackSession(context)?.let { restored ->
                val queue = restored.queue.ifEmpty { listOf(restored.song) }
                val idx = restored.songIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
                playerViewModel.restoreQueue(
                    queue,
                    SpotifyPlaybackContext.from(restored.spotifyContextKind, restored.spotifyContextId),
                    restored.shuffle,
                    restored.trackRepeat,
                )
                playerViewModel.updateSongState(
                    restored.song.coverUri,
                    restored.song.title,
                    restored.song.singer,
                    false,
                    restored.song.id,
                    idx,
                    restored.song.album,
                )
                SongPlayer.setRestorePoint(restored.song.url, restored.positionMs)
            }
        }
    }

    val accountResp by libraryViewModel.account.collectAsState()
    val account = (accountResp as? Response.Success)?.data ?: AccountModel()
    val nowPlayingTitle by playerViewModel.currentSongTitle
    val nowPlayingArtist by playerViewModel.currentSongSinger
    val nowPlayingCover by playerViewModel.currentSongCoverUri
    val isPlaying by playerViewModel.currentSongPlayingState

    // Reading themeRevision inside SpotuiTheme forces clean recomposition after phone theme sync.
    @Suppress("UNUSED_VARIABLE")
    val activeThemeRev = themeRevision

    SpotuiTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            when (val current = backStack.lastOrNull() ?: TvDestination.Home) {
                is TvDestination.Pairing -> TvPairingScreen(
                    allowCancel = current.allowCancel,
                    onPairedAndSynced = {
                        homeViewModel.refresh()
                        libraryViewModel.refresh()
                        likedSongsViewModel.refresh()
                        backStack.clear()
                        backStack.add(TvDestination.Home)
                    },
                    onManualSignIn = { backStack.add(TvDestination.ManualLogin) },
                    onCancel = { popBack() },
                )

                TvDestination.ManualLogin -> {
                    TvSignInScreen(
                        onSignedIn = {
                            homeViewModel.refresh()
                            libraryViewModel.refresh()
                            backStack.clear()
                            backStack.add(TvDestination.Home)
                        },
                        onBack = { popBack() },
                    )
                }

                TvDestination.Home -> TvHomeScreen(
                    homeViewModel = homeViewModel,
                    libraryViewModel = libraryViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenLikedSongs = {
                        playingFromContext = "Liked Songs"
                        navigateTo(TvDestination.LikedSongs)
                    },
                    onOpenPlaylist = { id, name ->
                        playingFromContext = name
                        navigateTo(TvDestination.Playlist(id, name))
                    },
                    onOpenAlbum = { name, artist ->
                        playingFromContext = name
                        navigateTo(TvDestination.Album(name, artist))
                    },
                    onOpenArtist = { name, id ->
                        playingFromContext = name
                        navigateTo(TvDestination.Artist(name, id))
                    },
                )

                TvDestination.Search -> TvSearchScreen(
                    searchViewModel = searchViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenAlbum = { name, artist ->
                        playingFromContext = name
                        navigateTo(TvDestination.Album(name, artist))
                    },
                    onOpenArtist = { name, id ->
                        playingFromContext = name
                        navigateTo(TvDestination.Artist(name, id))
                    },
                    onOpenCategory = { genre, title -> navigateTo(TvDestination.Category(genre, title)) },
                )

                is TvDestination.Category -> TvCategoryScreen(
                    genre = current.genre,
                    title = current.title,
                    categoryViewModel = categoryViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenPlaylist = { id, name ->
                        playingFromContext = name
                        navigateTo(TvDestination.Playlist(id, name))
                    },
                )

                TvDestination.Library -> TvLibraryScreen(
                    libraryViewModel = libraryViewModel,
                    likedSongsViewModel = likedSongsViewModel,
                    playerViewModel = playerViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenLikedSongs = {
                        playingFromContext = "Liked Songs"
                        navigateTo(TvDestination.LikedSongs)
                    },
                    onOpenPlaylist = { id, name ->
                        playingFromContext = name
                        navigateTo(TvDestination.Playlist(id, name))
                    },
                    onOpenAlbum = { name, artist ->
                        playingFromContext = name
                        navigateTo(TvDestination.Album(name, artist))
                    },
                    onOpenArtist = { name, id ->
                        playingFromContext = name
                        navigateTo(TvDestination.Artist(name, id))
                    },
                )

                TvDestination.LikedSongs -> TvLikedSongsScreen(
                    likedSongsViewModel = likedSongsViewModel,
                    playerViewModel = playerViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    onOpenAlbum = { name, artist -> navigateTo(TvDestination.Album(name, artist)) },
                )

                is TvDestination.Playlist -> TvPlaylistScreen(
                    playlistId = current.id,
                    initialName = current.name,
                    playlistViewModel = playlistViewModel,
                    playerViewModel = playerViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    onOpenAlbum = { name, artist -> navigateTo(TvDestination.Album(name, artist)) },
                )

                is TvDestination.Album -> TvAlbumScreen(
                    albumName = current.name,
                    artistName = current.artist,
                    albumViewModel = albumViewModel,
                    playerViewModel = playerViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    onOpenAlbum = { name, artist -> navigateTo(TvDestination.Album(name, artist)) },
                )

                is TvDestination.Artist -> TvArtistScreen(
                    artistName = current.name,
                    artistId = current.id,
                    artistViewModel = artistViewModel,
                    playerViewModel = playerViewModel,
                    account = account,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlayingArtist = nowPlayingArtist,
                    nowPlayingCover = nowPlayingCover,
                    isPlaying = isPlaying,
                    phoneOnline = phoneOnline,
                    onOpenNowPlaying = { navigateTo(TvDestination.NowPlaying) },
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    onOpenAlbum = { name, artist -> navigateTo(TvDestination.Album(name, artist)) },
                )

                TvDestination.NowPlaying -> TvNowPlayingScreen(
                    playerViewModel = playerViewModel,
                    lyricsViewModel = lyricsViewModel,
                    account = account,
                    phoneOnline = phoneOnline,
                    playingFromContext = playingFromContext,
                    onSelectHome = { navigateTo(TvDestination.Home) },
                    onSelectSearch = { navigateTo(TvDestination.Search) },
                    onSelectLibrary = { navigateTo(TvDestination.Library) },
                    onOpenSettings = { navigateTo(TvDestination.Settings) },
                    onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    onOpenAlbum = { name, artist -> navigateTo(TvDestination.Album(name, artist)) },
                    onBack = { popBack() },
                )

                TvDestination.Settings -> TvSettingsScreen(
                    account = account,
                    onBack = { popBack() },
                    onOpenPairing = { navigateTo(TvDestination.Pairing(allowCancel = true)) },
                    onLoggedOut = {
                        backStack.clear()
                        backStack.add(TvDestination.Pairing(allowCancel = false))
                    },
                )
            }
        }
    }
}
