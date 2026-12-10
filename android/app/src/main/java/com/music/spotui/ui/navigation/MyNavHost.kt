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

package com.music.spotui.ui.navigation

import android.os.Build
import android.util.Log
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.modes.AppModes
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.stream.PlaybackQueueUi
import com.music.spotui.ui.extensions.ExtensionDetailScreen
import com.music.spotui.ui.extensions.ExtensionsScreen
import com.music.spotui.ui.onboarding.OnboardingScreen
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.PermissionsScreen
import com.music.spotui.ui.onboarding.SetupScreen
import com.music.spotui.ui.plugins.DangerousModeScreen
import com.music.spotui.ui.plugins.DangerousModeStateHolder
import com.music.spotui.ui.plugins.PluginApprovalScreen
import com.music.spotui.ui.plugins.PluginApprovalStateHolder
import com.music.spotui.ui.plugins.PluginSettingsDependencies
import com.music.spotui.ui.screens.AlbumScreen
import com.music.spotui.ui.screens.ArtistReleasesScreen
import com.music.spotui.ui.screens.ArtistScreen
import com.music.spotui.ui.screens.CategoryScreen
import com.music.spotui.ui.screens.DownloadsScreen
import com.music.spotui.ui.screens.HistoryScreen
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryScreen
import com.music.spotui.ui.screens.LikedSongsScreen
import com.music.spotui.ui.screens.PlayerScreen
import com.music.spotui.ui.screens.rememberCanvasPreload
import com.music.spotui.ui.screens.PlaylistScreen
import com.music.spotui.ui.screens.QueueScreen
import com.music.spotui.ui.screens.SearchScreen
import com.music.spotui.ui.screens.SettingsScreen
import com.music.spotui.ui.screens.ShowScreen
import com.music.spotui.ui.screens.SpotifyLoginScreen
import com.music.spotui.ui.viewmodel.PlayerViewModel

/**
 * Navigation host for the main screens.
 *
 * The start destination is the login screen until a Spotify session exists,
 * otherwise the tab selected by [Controls.start]. The host binds the shared
 * navigation controller to the artist and queue overlays, applies the backdrop
 * hook from [LookUi], and restores the last playback session so the mini
 * player shows the previous track. The Library route receives
 * [onOpenProfilePanel] so it can open the shared account panel.
 */

@Composable
fun MyNavHost(
    navHostController: NavHostController,
    bottomBarState: MutableState<Boolean>,
    bottomBarPlayerState: MutableState<Boolean>,
    onOpenProfilePanel: (AccountModel, () -> Unit) -> Unit,
) {
    PlaybackArtists.bindNav(navHostController)
    PlaybackQueueUi.bindNav(navHostController)

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val playerState by playerViewModel.currentSongTitle
    val trackId = playerViewModel.queue.value
        .firstOrNull { it.id == playerViewModel.currentSongId.value }?.spotifyTrackId.orEmpty()
    val currentBackStackEntry by navHostController.currentBackStackEntryAsState()
    val playerRouteActive = currentBackStackEntry?.destination?.route == Routes.Player.route
    val canvas = rememberUpdatedState(rememberCanvasPreload(trackId, playerViewModel, playerRouteActive))

    val context = LocalContext.current
    val modes = AppModes.ensure(context)
    val startDestination = remember {
        when {
            !modes.chosen -> Routes.Onboarding.route
            modes.spotify && SpotifySession.spDc(context).isBlank() -> Routes.Login.route
            OnboardingState.needsSetup(context) -> Routes.Permissions.route
            else -> Controls.start(Routes.Home.route)
        }
    }

    // Restore the last session: put the track and its queue back into the mini
    // player (paused) and arm the player to resume from the saved position on
    // the first play tap.
    LaunchedEffect(Unit) {
        if (playerViewModel.currentSongTitle.value.isBlank()) {
            loadLastPlaybackSession(context)?.let { restored ->
                // An empty saved queue restores the song alone. The index points at the song
                // in the restored queue: the saved index when that slot still holds the song,
                // otherwise the first slot with the same identifier.
                val queue = restored.queue.ifEmpty { listOf(restored.song) }
                val savedIndex = restored.songIndex
                val index = if (savedIndex in queue.indices && queue[savedIndex].id == restored.song.id) {
                    savedIndex
                } else {
                    queue.indexOfFirst { it.id == restored.song.id }.takeIf { it >= 0 } ?: savedIndex
                }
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
                    index,
                    restored.song.album,
                )
                com.music.spotui.di.SongPlayer.setRestorePoint(
                    restored.song.url,
                    restored.positionMs,
                )
            }
        }
    }

    NavHost(
        navController = navHostController,
        startDestination = startDestination,
        modifier = LookUi.backdrop() as Modifier,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {
        composable(Routes.Onboarding.route) {
            LaunchedEffect(Unit) {
                bottomBarState.value = false
                bottomBarPlayerState.value = false
            }
            OnboardingScreen(navHostController)
        }
        composable(
            Routes.Login.route,
            enterTransition = { fadeIn(tween(420)) },
            exitTransition = { fadeOut(tween(320)) },
        ) {
            LaunchedEffect(Unit) {
                bottomBarState.value = false
                bottomBarPlayerState.value = false
            }
            SpotifyLoginScreen(navHostController)
        }
        composable(
            Routes.Permissions.route,
            enterTransition = { fadeIn(tween(420)) },
            exitTransition = { fadeOut(tween(320)) },
        ) {
            LaunchedEffect(Unit) {
                bottomBarState.value = false
                bottomBarPlayerState.value = false
            }
            PermissionsScreen(navHostController)
        }
        composable(
            Routes.Setup.route,
            enterTransition = { fadeIn(tween(420)) },
            exitTransition = { fadeOut(tween(380)) },
        ) {
            LaunchedEffect(Unit) {
                bottomBarState.value = false
                bottomBarPlayerState.value = false
            }
            SetupScreen(navHostController)
        }
        composable(
            Routes.Home.route,
            enterTransition = {
                val from = initialState.destination.route.orEmpty()
                if (from == Routes.Setup.route) {
                    fadeIn(tween(520, delayMillis = 60)) + scaleIn(tween(620, easing = FastOutSlowInEasing), initialScale = 0.94f)
                } else {
                    EnterTransition.None
                }
            },
        ) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            HomeScreen(navHostController, onOpenProfilePanel)
        }
        composable(Routes.Search.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            SearchScreen(navHostController)
        }
        composable(Routes.Library.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            LibraryScreen(navHostController, onOpenProfilePanel)
        }
        composable(Routes.Player.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = false
                bottomBarPlayerState.value = playerState != ""
            }
            PlayerScreen(navHostController, canvas.value)
        }
        composable(Routes.Queue.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = false
                bottomBarPlayerState.value = false
            }
            QueueScreen(navHostController)
        }
        composable(Routes.Liked.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            LikedSongsScreen(navHostController)
        }
        composable(Routes.Downloads.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            DownloadsScreen(navHostController)
        }
        composable(Routes.Settings.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            SettingsScreen(navHostController)
        }
        composable(Routes.History.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            HistoryScreen(navHostController)
        }
        composable(
            "${Routes.TvCompanion.route}?pairUri={pairUri}",
            arguments = listOf(navArgument("pairUri") { defaultValue = "" }),
        ) { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val pairUri = entry.arguments?.getString("pairUri").orEmpty()
            com.music.spotui.tvsync.ui.TvCompanionScreen(
                onBack = { navHostController.popBackStack() },
                initialPairUri = pairUri.takeIf { it.isNotBlank() },
            )
        }
        composable(Routes.TvCompanion.route) {
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            com.music.spotui.tvsync.ui.TvCompanionScreen(
                onBack = { navHostController.popBackStack() },
            )
        }
        composable(
            "${Routes.Extensions.route}?order={openOrder}",
            arguments = listOf(
                navArgument("openOrder") {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
        ) { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val openOrder = entry.arguments?.getBoolean("openOrder") == true
            ExtensionsScreen(
                onBack = { navHostController.popBackStack() },
                onOpenDetail = { id -> navHostController.navigate(extensionDetailRoute(id)) },
                onOpenApproval = { id -> navHostController.navigate(extensionApproveRoute(id)) },
                onOpenDangerousMode = { id -> navHostController.navigate(extensionDangerousRoute(id)) },
                initialOpenOrder = openOrder,
            )
        }
        composable("${Routes.Extensions.route}/{extensionId}") { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val id = entry.arguments?.getString("extensionId").orEmpty()
            ExtensionDetailScreen(
                extensionId = id,
                onBack = { navHostController.popBackStack() },
                onOpenApproval = { pluginId -> navHostController.navigate(extensionApproveRoute(pluginId)) },
                onOpenDangerousMode = { pluginId -> navHostController.navigate(extensionDangerousRoute(pluginId)) },
                onOpenDebug = { pluginId -> navHostController.navigate(extensionDebugRoute(pluginId)) },
            )
        }
        composable("${Routes.Extensions.route}/{pluginId}/debug") { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            com.music.spotui.ui.extensions.ExtensionDebugScreen(
                extensionId = entry.arguments?.getString("pluginId").orEmpty(),
                onBack = { navHostController.popBackStack() },
            )
        }
        composable("${Routes.Extensions.route}/{pluginId}/approve") { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val id = entry.arguments?.getString("pluginId").orEmpty()
            val host = SpotishitPlugins.host
            if (host != null) {
                val deps = remember(host) { PluginSettingsDependencies.fromHost(host, context) }
                val approval = remember(deps) { PluginApprovalStateHolder(deps.catalog, deps.trustStore) }
                PluginApprovalScreen(
                    stateHolder = approval,
                    pluginId = id,
                    onBack = { navHostController.popBackStack() },
                    onApproved = { navHostController.popBackStack() },
                )
            }
        }
        composable("${Routes.Extensions.route}/{pluginId}/dangerous") { entry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val id = entry.arguments?.getString("pluginId").orEmpty()
            val host = SpotishitPlugins.host
            if (host != null) {
                val deps = remember(host) { PluginSettingsDependencies.fromHost(host, context) }
                val dangerous = remember(deps) {
                    DangerousModeStateHolder(deps.catalog, deps.trustStore, deps.dangerousMode)
                }
                DangerousModeScreen(
                    stateHolder = dangerous,
                    pluginId = id,
                    onBack = { navHostController.popBackStack() },
                    onOpenApproval = { pluginId -> navHostController.navigate(extensionApproveRoute(pluginId)) },
                )
            }
        }
        composable(
            "${Routes.Category.route}/{genre}?title={title}",
            arguments = listOf(navArgument("title") { defaultValue = "" }),
        ) { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val genre = navBackStackEntry.arguments?.getString("genre").orEmpty()
            val title = navBackStackEntry.arguments?.getString("title").orEmpty()
            CategoryScreen(navHostController, genre = genre, title = title.ifBlank { genre })
        }
        composable(
            "${Routes.Album.route}/{uString}?artist={artist}&date={date}",
            arguments = listOf(
                navArgument("artist") { defaultValue = "" },
                navArgument("date") { defaultValue = "" },
            ),
        ) { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val uId = navBackStackEntry.arguments?.getString("uString")
            val artist = navBackStackEntry.arguments?.getString("artist").orEmpty()
            val date = navBackStackEntry.arguments?.getString("date").orEmpty()
            uId?.let { id ->
                AlbumScreen(navController = navHostController, albumName = id, artist = artist, releaseDate = date)
            }
        }
        composable(
            "${Routes.Playlist.route}/{pId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val pId = navBackStackEntry.arguments?.getString("pId")
            val name = navBackStackEntry.arguments?.getString("name").orEmpty()
            pId?.let { PlaylistScreen(navHostController, playlistId = it, playlistName = name) }
        }
        composable(
            "${Routes.Show.route}/{sId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val sId = navBackStackEntry.arguments?.getString("sId")
            val name = navBackStackEntry.arguments?.getString("name").orEmpty()
            sId?.let { ShowScreen(navHostController, showId = it, showName = name) }
        }
        composable("${Routes.ArtistReleases.route}/{aString}") { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val aId = navBackStackEntry.arguments?.getString("aString")
            aId?.let { ArtistReleasesScreen(navHostController, it) }
        }
        composable(
            "${Routes.Artist.route}/{aString}?id={artistId}",
            arguments = listOf(navArgument("artistId") { defaultValue = "" }),
        ) { navBackStackEntry ->
            LaunchedEffect(playerState) {
                bottomBarState.value = true
                bottomBarPlayerState.value = playerState != ""
            }
            val aId = navBackStackEntry.arguments?.getString("aString")
            val artistId = navBackStackEntry.arguments?.getString("artistId").orEmpty()
            aId?.let { ArtistScreen(navHostController, it, artistId) }
        }
    }
}
