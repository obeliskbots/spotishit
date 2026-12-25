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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.TvPairingServer
import com.music.spotui.tvsync.TvRemote
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.components.awaitVisibleOr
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
import com.music.spotui.ui.viewmodel.ShowViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/** Navigation destinations within the Spotishit TV 10-foot interface. */
sealed class TvDestination {
    data class Pairing(val allowCancel: Boolean = false) : TvDestination()
    data object ManualLogin : TvDestination()
    data object Home : TvDestination()
    data object Search : TvDestination()
    data object Library : TvDestination()
    data object LikedSongs : TvDestination()
    data class Playlist(val id: String, val name: String) : TvDestination()
    /** [id] is the release, or a song of it (AlbumPageCache.ofSong): several releases can share a name. */
    data class Album(val name: String, val artist: String, val id: String = "") : TvDestination()
    data class Artist(val name: String, val id: String) : TvDestination()
    data class Show(val id: String, val name: String) : TvDestination()
    data class Category(val genre: String, val title: String) : TvDestination()
    data object NowPlaying : TvDestination()
    data object Settings : TvDestination()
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
    //noinspection RememberReturnType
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
    val showViewModel: ShowViewModel = hiltViewModel()
    val searchViewModel: SearchViewModel = hiltViewModel()
    val lyricsViewModel: LyricsViewModel = hiltViewModel()
    val categoryViewModel: com.music.spotui.ui.viewmodel.CategoryViewModel = hiltViewModel()

    // A TV that is paired with a phone without an account is set up as well.
    val setUp = remember { SpotifySession.spDc(context).isNotBlank() || TvSyncStore.pairedPhone(context) != null }
    val savedPages = rememberSaveableStateHolder()
    val pages = remember {
        TvPages(if (setUp) TvDestination.Home else TvDestination.Pairing(allowCancel = false), savedPages)
    }

    fun navigateTo(dest: TvDestination) {
        if (pages.current == dest) return
        if (dest == TvDestination.Home || dest == TvDestination.Search || dest == TvDestination.Library) {
            pages.startOver(dest)
        } else {
            pages.open(dest)
        }
    }

    BackHandler(enabled = pages.canGoBack) { pages.back() }

    TvPlaybackNotices()

    // Lets the paired phone control playback and start tracks on this TV (see TvRemote).
    DisposableEffect(playerViewModel) {
        TvRemote.controller = object : TvRemote.Controller {
            override fun next() = playerViewModel.playNextSongs(playerViewModel.queue.value, context)
            override fun previous() = playerViewModel.playPreviousSong(playerViewModel.queue.value, context)
            override fun setShuffle(on: Boolean) {
                com.music.spotui.play.LocalShuffle.set(if (on) "shuffle" else "off")
            }
            override fun setRepeat(on: Boolean) = playerViewModel.updateRepeatState(on)
            override fun playQueue(songs: List<SongsModel>, index: Int) {
                val song = songs.getOrNull(index) ?: return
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
                    album = playerViewModel.songAlbum.value,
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
        snapshotFlow {
            playerViewModel.currentSongId.value to playerViewModel.currentSongPlayingState.value
        }.collect { com.music.spotui.tvsync.TvPhoneLink.stateChanged(context) }
    }

    // The phone's list of downloads and cached copies changes as the phone plays music, so it is
    // fetched again every minute while the TV interface runs (one small request).
    LaunchedEffect(Unit) {
        while (true) {
            // While the phone cannot be reached it is looked for more often, so the TV reconnects
            // soon after the phone is back on the Wi-Fi.
            val commands = TvSyncStore.phoneCommands.value
            kotlinx.coroutines.delay(if (TvSyncStore.phoneOnline.value) 60_000L else 20_000L)
            // While the app is hidden, no music plays and the phone does not use this TV, nothing
            // needs the list, and each request would wake the phone as well.
            awaitVisibleOr(merge(snapshotFlow { playerViewModel.currentSongPlayingState.value }, TvSyncStore.phoneCommands.map { it != commands }))
            withContext(Dispatchers.IO) {
                runCatching { PhoneDownloadCatalog.refreshFromPhone(context, force = false) }
            }
        }
    }

    // Boot TV sync receiver, hydrate paired phone download catalog, and restore last playback.
    LaunchedEffect(Unit) {
        // The saved session is restored first, through the startup restore that the phone
        // shares, so the phone refresh below (a network request) does not hold it up. It is
        // skipped when something started playing in the meantime.
        playerViewModel.restoreStoredSession(context)
        TvPairingServer.ensureStarted(context)
        TvSyncStore.pairedPhone(context)
        PhoneDownloadCatalog.hydrate(context)
        withContext(Dispatchers.IO) {
            PhoneDownloadCatalog.refreshFromPhone(context, force = false)
        }
    }

    val accountResp by libraryViewModel.account.collectAsState()
    val account = (accountResp as? Response.Success)?.data ?: AccountModel()
    // The account session the shown account was loaded for; TV Log out is made only for it (H37).
    val accountScope by libraryViewModel.accountScope.collectAsState()
    val nowPlayingTitle by playerViewModel.currentSongTitle
    val nowPlayingArtist by playerViewModel.currentSongSinger
    val nowPlayingCover by playerViewModel.currentSongCoverUri
    val isPlaying by playerViewModel.currentSongPlayingState

    // Reading themeRevision here forces clean recomposition after phone theme sync, which may
    // bring another language as well.
    val rightToLeft = remember(themeRevision) { Lang.isRightToLeft() }

    // The television's screensaver would otherwise cover the player in the middle of a song. Once
    // the music is paused, its timer starts again.
    val awake = if (isPlaying) Modifier.keepScreenOn() else Modifier

    TvTheme(rightToLeft) {
        Box(modifier = Modifier.fillMaxSize().then(awake)) {
            pages.Show { current ->
                when (current) {
                    is TvDestination.Pairing -> TvPairingScreen(
                        allowCancel = current.allowCancel,
                        onPairedAndSynced = {
                            homeViewModel.refresh()
                            libraryViewModel.refresh()
                            likedSongsViewModel.refresh()
                            pages.startOver(TvDestination.Home)
                        },
                        onManualSignIn = { pages.open(TvDestination.ManualLogin) },
                        onCancel = { pages.back() },
                    )

                    TvDestination.ManualLogin -> {
                        TvSignInScreen(
                            onSignedIn = {
                                homeViewModel.refresh()
                                libraryViewModel.refresh()
                                pages.startOver(TvDestination.Home)
                            },
                            onBack = { pages.back() },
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
                        onOpenLikedSongs = { navigateTo(TvDestination.LikedSongs) },
                        onOpenPlaylist = { id, name -> navigateTo(TvDestination.Playlist(id, name)) },
                        onOpenAlbum = { name, artist, id -> navigateTo(TvDestination.Album(name, artist, id)) },
                        onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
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
                        onOpenAlbum = { name, artist, id -> navigateTo(TvDestination.Album(name, artist, id)) },
                        onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                        onOpenShow = { id, name -> navigateTo(TvDestination.Show(id, name)) },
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
                        onOpenPlaylist = { id, name -> navigateTo(TvDestination.Playlist(id, name)) },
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
                        onOpenLikedSongs = { navigateTo(TvDestination.LikedSongs) },
                        onOpenPlaylist = { id, name -> navigateTo(TvDestination.Playlist(id, name)) },
                        onOpenAlbum = { name, artist, id -> navigateTo(TvDestination.Album(name, artist, id)) },
                        onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                    )

                    TvDestination.LikedSongs,
                    is TvDestination.Playlist,
                    is TvDestination.Album,
                    is TvDestination.Artist,
                    is TvDestination.Show -> {
                        val detailChrome = TvDetailChrome(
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
                            onOpenAlbum = { name, artist, id -> navigateTo(TvDestination.Album(name, artist, id)) },
                            onOpenShow = { id, name -> navigateTo(TvDestination.Show(id, name)) },
                        )
                        when (current) {
                            TvDestination.LikedSongs -> TvLikedSongsScreen(likedSongsViewModel, detailChrome)
                            is TvDestination.Playlist -> TvPlaylistScreen(current.id, current.name, playlistViewModel, detailChrome)
                            is TvDestination.Album -> TvAlbumScreen(current.name, current.artist, current.id, albumViewModel, detailChrome)
                            is TvDestination.Artist -> TvArtistScreen(current.name, current.id, artistViewModel, detailChrome)
                            is TvDestination.Show -> TvShowScreen(current.id, current.name, showViewModel, detailChrome)
                            else -> Unit
                        }
                    }

                    TvDestination.NowPlaying -> TvNowPlayingScreen(
                        playerViewModel = playerViewModel,
                        lyricsViewModel = lyricsViewModel,
                        account = account,
                        phoneOnline = phoneOnline,
                        onSelectHome = { navigateTo(TvDestination.Home) },
                        onSelectSearch = { navigateTo(TvDestination.Search) },
                        onSelectLibrary = { navigateTo(TvDestination.Library) },
                        onOpenSettings = { navigateTo(TvDestination.Settings) },
                        onOpenArtist = { name, id -> navigateTo(TvDestination.Artist(name, id)) },
                        onOpenAlbum = { name, artist, id -> navigateTo(TvDestination.Album(name, artist, id)) },
                        onOpenShow = { id, name -> navigateTo(TvDestination.Show(id, name)) },
                        onBack = { pages.back() },
                    )

                    TvDestination.Settings -> TvSettingsScreen(
                        account = account,
                        accountScope = accountScope,
                        onBack = { pages.back() },
                        onOpenPairing = { navigateTo(TvDestination.Pairing(allowCancel = true)) },
                        onLoggedOut = {
                            pages.startOver(TvDestination.Pairing(allowCancel = false))
                        },
                    )
                }
            }
        }
    }
}

/**
 * The app's theme, laid out in the reading direction of the app's language. The language comes from
 * the phone, so it can be another one than the television's, which Android follows.
 */
@Composable
internal fun TvTheme(rightToLeft: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides if (rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        SpotuiTheme(content = content)
    }
}
