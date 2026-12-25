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

import android.content.Context
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.music.spotui.audiobook.BookRef
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.home.HomeModules
import com.music.spotui.library.ServersScreen
import com.music.spotui.local.LocalGroup
import com.music.spotui.modes.AppModes
import com.music.spotui.playcount.CatchupScreen
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.preview.PreviewScreen
import com.music.spotui.radio.RadioScreen
import com.music.spotui.releases.NEW_RELEASES_ROUTE
import com.music.spotui.releases.NewReleasesScreen
import com.music.spotui.replay.ReplayRoute
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.tvsync.ui.TvCompanionScreen
import com.music.spotui.ui.bedtime.BedtimeScreen
import com.music.spotui.ui.bedtime.BedtimeSetup
import com.music.spotui.ui.drive.DrivePage
import com.music.spotui.ui.drive.DriveScreen
import com.music.spotui.ui.drive.DriveSongsScreen
import com.music.spotui.ui.extensions.ExtensionDebugScreen
import com.music.spotui.ui.extensions.ExtensionDetailScreen
import com.music.spotui.ui.extensions.ExtensionsScreen
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.nowplaying.recordedForPageBehind
import com.music.spotui.ui.onboarding.OnboardingScreen
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.PermissionsScreen
import com.music.spotui.ui.onboarding.SetupScreen
import com.music.spotui.ui.onboarding.afterDrive
import com.music.spotui.ui.onboarding.afterSignIn
import com.music.spotui.ui.plugins.DangerousModeScreen
import com.music.spotui.ui.plugins.DangerousModeStateHolder
import com.music.spotui.ui.plugins.PluginApprovalScreen
import com.music.spotui.ui.plugins.PluginApprovalStateHolder
import com.music.spotui.ui.plugins.dangerousModeControl
import com.music.spotui.ui.screens.AlbumScreen
import com.music.spotui.ui.screens.ArtistReleasesScreen
import com.music.spotui.ui.screens.ArtistScreen
import com.music.spotui.ui.screens.AudiobookScreen
import com.music.spotui.ui.screens.CachedSongsScreen
import com.music.spotui.ui.screens.CanvasPreload
import com.music.spotui.ui.screens.CategoryScreen
import com.music.spotui.ui.screens.DownloadsScreen
import com.music.spotui.ui.screens.EpisodeScreen
import com.music.spotui.ui.screens.HistoryScreen
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryFolderScreen
import com.music.spotui.ui.screens.LibraryScreen
import com.music.spotui.ui.screens.LikedSongsScreen
import com.music.spotui.ui.screens.LocalGroupScreen
import com.music.spotui.ui.screens.PlayerPull
import com.music.spotui.ui.screens.PlayerScreen
import com.music.spotui.ui.screens.PlaylistScreen
import com.music.spotui.ui.screens.SearchScreen
import com.music.spotui.ui.screens.SettingsScreen
import com.music.spotui.ui.screens.ShowScreen
import com.music.spotui.ui.screens.SpotifyLoginScreen
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.vibes.CustomizeMode

/**
 * Navigation host for the main screens.
 *
 * The start destination is the login screen until a Spotify session exists,
 * otherwise the tab selected by [Controls.start]. The host binds the shared
 * navigation controller to the artist and queue overlays, applies the backdrop
 * hook from [LookUi], and restores the last playback session so the mini
 * player shows the previous track. The Library route receives
 * [onOpenProfilePanel] so it can open the shared account panel, and Now
 * Playing the prepared [canvas] of the current track.
 */
@Composable
internal fun MyNavHost(
    navHostController: NavHostController,
    bottomBarState: MutableState<Boolean>,
    bottomBarPlayerState: MutableState<Boolean>,
    canvas: State<CanvasPreload>,
    onOpenProfilePanel: (AccountModel) -> Unit,
) {
    PlaybackArtists.bindNav(navHostController)

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val bars = remember { BarsOverPages(bottomBarState, bottomBarPlayerState, playerViewModel.currentSongTitle) }
    val currentBackStackEntry by navHostController.currentBackStackEntryAsState()
    // Gives memory that start-up and earlier screens left behind back once a screen has settled
    // (see IdleCollect). The wait follows the back-stack entry itself, so two entries of the same
    // route do not share it.
    val idleContext = LocalContext.current
    LaunchedEffect(currentBackStackEntry) {
        currentBackStackEntry?.let { com.music.spotui.ui.IdleCollect.afterSettle(idleContext, it) { playerViewModel.currentSongId.value } }
    }

    val context = LocalContext.current
    val modes = AppModes.ensure(context)
    val startDestination = remember {
        when {
            !modes.chosen -> Routes.Onboarding.route
            modes.spotify && SpotifySession.spDc(context).isBlank() -> Routes.Login.route
            OnboardingState.needsSetup(context) -> afterSignIn(context)
            else -> Controls.start(Routes.Home.route)
        }
    }

    // Restore the last session: put the track and its queue back into the mini
    // player (paused) and arm the player to resume from the saved position on
    // the first play tap. The playback service restores through the same
    // startup restore, which is skipped when a track was set in the meantime.
    // It reads the whole stored session, its queue included, before it returns. The activity has
    // done this already (see SessionStartup.begin), unless its reading failed.
    LaunchedEffect(Unit) {
        playerViewModel.restoreStoredSession(context)
    }

    NavHost(
        navController = navHostController,
        startDestination = startDestination,
        modifier = Modifier.recordedForPageBehind().then(LookUi.backdrop()),
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {
        firstStart(navHostController, bars, context)
        tabs(navHostController, bars, onOpenProfilePanel)
        // The bars stay as the page below has them: Now Playing covers them while it is in its place.
        composable(Routes.Player.route, popExitTransition = { PlayerPull.exit() }) {
            // In a window with room for it, Now Playing is a pane beside the pages (NowPlayingPane).
            // The Customize editor keeps the page, which shows all of what it edits.
            if (NowPlayingPane.fits && !CustomizeMode.open) {
                LaunchedEffect(Unit) { NowPlayingPane.replacePage(navHostController) }
            } else {
                PlayerScreen(navHostController, canvas.value)
            }
        }
        ownLists(navHostController, bars)
        catalog(navHostController, bars)
        others(navHostController, bars)
        settings(navHostController, bars)
        extensions(navHostController, bars)
    }

    // Back closes Now Playing as the arrow on it does. This comes right after the graph, so what is
    // opened over the page still takes Back first.
    val player = PlayerPull.page
    BackHandler(
        enabled = player != null && !player.closing && !CustomizeMode.open &&
            currentBackStackEntry?.destination?.route == Routes.Player.route &&
            navHostController.previousBackStackEntry != null,
    ) { player?.leave() }
}

/** The tab bar and the mini player, which each page leaves in sight or puts away when it opens. */
private class BarsOverPages(
    private val tabBar: MutableState<Boolean>,
    private val miniPlayer: MutableState<Boolean>,
    private val songTitle: State<String>,
) {
    /** Shows both, the mini player only while there is a song. */
    @Composable
    fun Show(tabs: Boolean = true, player: Boolean = true) {
        val title = songTitle.value
        LaunchedEffect(title, tabs, player) {
            tabBar.value = tabs
            miniPlayer.value = player && title != ""
        }
    }

    /** The page has the whole screen. */
    @Composable
    fun Hide() {
        LaunchedEffect(Unit) {
            tabBar.value = false
            miniPlayer.value = false
        }
    }
}

/** The pages of the first start, which fade into each other. */
private fun NavGraphBuilder.firstStart(nav: NavHostController, bars: BarsOverPages, context: Context) {
    composable(Routes.Onboarding.route) {
        bars.Hide()
        OnboardingScreen(nav)
    }
    composable(
        Routes.Login.route,
        enterTransition = { fadeIn(tween(420)) },
        exitTransition = { fadeOut(tween(320)) },
    ) {
        bars.Hide()
        SpotifyLoginScreen(nav)
    }
    composable(
        Routes.DriveSetup.route,
        enterTransition = { fadeIn(tween(420)) },
        exitTransition = { fadeOut(tween(320)) },
    ) {
        bars.Hide()
        val next: () -> Unit = {
            nav.navigate(afterDrive(context)) { popUpTo(Routes.DriveSetup.route) { inclusive = true } }
        }
        DrivePage(onDone = next, onLater = next)
    }
    composable(
        Routes.BedtimeSetup.route,
        enterTransition = { fadeIn(tween(420)) },
        exitTransition = { fadeOut(tween(320)) },
    ) {
        bars.Hide()
        BedtimeSetup(onDone = {
            nav.navigate(Routes.Permissions.route) { popUpTo(Routes.BedtimeSetup.route) { inclusive = true } }
        })
    }
    composable(
        Routes.Permissions.route,
        enterTransition = { fadeIn(tween(420)) },
        exitTransition = { fadeOut(tween(320)) },
    ) {
        bars.Hide()
        PermissionsScreen(nav)
    }
    composable(
        Routes.Setup.route,
        enterTransition = { fadeIn(tween(420)) },
        exitTransition = { fadeOut(tween(380)) },
    ) {
        bars.Hide()
        SetupScreen(nav)
    }
}

/** The three tabs. */
private fun NavGraphBuilder.tabs(nav: NavHostController, bars: BarsOverPages, onOpenProfilePanel: (AccountModel) -> Unit) {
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
        // The Minimal Home has its own player, so the mini player steps aside there.
        val homeArrangement by HomeModules.state.collectAsState()
        bars.Show(player = !homeArrangement.ownPlayer)
        HomeScreen(nav, onOpenProfilePanel)
    }
    composable(Routes.Search.route) {
        bars.Show()
        SearchScreen(nav)
    }
    composable(Routes.Library.route) {
        bars.Show()
        LibraryScreen(nav, onOpenProfilePanel)
    }
}

/** The listener's own lists and what is on the phone. */
private fun NavGraphBuilder.ownLists(nav: NavHostController, bars: BarsOverPages) {
    composable(Routes.Liked.route) {
        bars.Show()
        LikedSongsScreen(nav)
    }
    composable("${Routes.Folder.route}/{folderId}") { entry ->
        bars.Show()
        LibraryFolderScreen(
            nav,
            entry.arguments?.getString("folderId").orEmpty(),
        )
    }
    composable(Routes.Downloads.route) {
        bars.Show()
        DownloadsScreen(nav)
    }
    composable(Routes.Cached.route) {
        bars.Show()
        CachedSongsScreen(nav)
    }
    composable(Routes.DriveSongs.route) {
        bars.Show()
        DriveSongsScreen(nav)
    }
    composable(
        "${Routes.LocalMusic.route}/{kind}?key={key}",
        arguments = listOf(navArgument("key") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val kind = navBackStackEntry.arguments?.getString("kind")
        val key = navBackStackEntry.arguments?.getString("key").orEmpty()
        LocalGroup.Kind.entries.firstOrNull { it.name == kind }?.let { LocalGroupScreen(nav, it, key) }
    }
    composable("${Routes.Servers.route}?place={place}", listOf(navArgument("place") { defaultValue = "" })) { entry ->
        bars.Show()
        ServersScreen(nav, entry)
    }
    composable(Routes.History.route) {
        bars.Show()
        HistoryScreen(nav)
    }
}

/** What the catalogue has a page for. */
private fun NavGraphBuilder.catalog(nav: NavHostController, bars: BarsOverPages) {
    composable(
        "${Routes.Category.route}/{genre}?title={title}",
        arguments = listOf(navArgument("title") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val genre = navBackStackEntry.arguments?.getString("genre").orEmpty()
        val title = navBackStackEntry.arguments?.getString("title").orEmpty()
        CategoryScreen(nav, genre = genre, title = title.ifBlank { genre })
    }
    composable(
        "${Routes.Album.route}/{uString}?artist={artist}&date={date}&id={id}",
        arguments = listOf(
            navArgument("artist") { defaultValue = "" },
            navArgument("date") { defaultValue = "" },
            navArgument("id") { defaultValue = "" },
        ),
    ) { navBackStackEntry ->
        bars.Show()
        val uId = navBackStackEntry.arguments?.getString("uString")
        val artist = navBackStackEntry.arguments?.getString("artist").orEmpty()
        val date = navBackStackEntry.arguments?.getString("date").orEmpty()
        val albumId = navBackStackEntry.arguments?.getString("id").orEmpty()
        uId?.let { name ->
            AlbumScreen(navController = nav, albumName = name, artist = artist, releaseDate = date, albumId = albumId)
        }
    }
    composable(
        "${Routes.Playlist.route}/{pId}?name={name}",
        arguments = listOf(navArgument("name") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val pId = navBackStackEntry.arguments?.getString("pId")
        val name = navBackStackEntry.arguments?.getString("name").orEmpty()
        pId?.let { PlaylistScreen(nav, playlistId = it, playlistName = name) }
    }
    composable(
        "${Routes.Show.route}/{sId}?name={name}",
        arguments = listOf(navArgument("name") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val sId = navBackStackEntry.arguments?.getString("sId")
        val name = navBackStackEntry.arguments?.getString("name").orEmpty()
        sId?.let { ShowScreen(nav, showId = it, showName = name) }
    }
    composable(
        "${Routes.Episode.route}/{eId}?name={name}&start={start}",
        arguments = listOf(navArgument("name") { defaultValue = "" }, navArgument("start") { defaultValue = 0L }),
    ) { navBackStackEntry ->
        bars.Show()
        val eId = navBackStackEntry.arguments?.getString("eId")
        val name = navBackStackEntry.arguments?.getString("name").orEmpty()
        val start = navBackStackEntry.arguments?.getLong("start") ?: 0L
        eId?.let { EpisodeScreen(nav, episodeId = it, title = name, startMs = start) }
    }
    composable(
        "${Routes.Audiobook.route}/{bId}?name={name}&author={author}&cover={cover}",
        arguments = listOf(
            navArgument("name") { defaultValue = "" },
            navArgument("author") { defaultValue = "" },
            navArgument("cover") { defaultValue = "" },
        ),
    ) { navBackStackEntry ->
        bars.Show()
        val args = navBackStackEntry.arguments
        val bId = args?.getString("bId")
        bId?.let {
            AudiobookScreen(
                nav,
                BookRef(
                    id = it,
                    title = args.getString("name").orEmpty(),
                    author = args.getString("author").orEmpty(),
                    cover = args.getString("cover").orEmpty(),
                ),
            )
        }
    }
    composable(
        "${Routes.ArtistReleases.route}/{aString}?id={artistId}",
        arguments = listOf(navArgument("artistId") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val aId = navBackStackEntry.arguments?.getString("aString")
        val artistId = navBackStackEntry.arguments?.getString("artistId").orEmpty()
        aId?.let { ArtistReleasesScreen(nav, it, artistId) }
    }
    composable(
        "${Routes.Artist.route}/{aString}?id={artistId}",
        arguments = listOf(navArgument("artistId") { defaultValue = "" }),
    ) { navBackStackEntry ->
        bars.Show()
        val aId = navBackStackEntry.arguments?.getString("aString")
        val artistId = navBackStackEntry.arguments?.getString("artistId").orEmpty()
        aId?.let { ArtistScreen(nav, it, artistId) }
    }
    composable(NEW_RELEASES_ROUTE) {
        bars.Show()
        NewReleasesScreen(nav)
    }
}

/** Pages with something to play or to look at that belong to no list. */
private fun NavGraphBuilder.others(nav: NavHostController, bars: BarsOverPages) {
    composable(Routes.Radio.route) {
        bars.Show()
        RadioScreen(nav)
    }
    composable(Routes.Previews.route) {
        // The reel fills the screen, so the tab bar and the mini player step aside.
        bars.Hide()
        PreviewScreen(nav)
    }
    composable(PlaylistPreviews.ROUTE) {
        // A playlist's previews fill the screen in the same way.
        bars.Hide()
        PreviewScreen(nav, playlist = true)
    }
    composable(
        "${Routes.Replay.route}?year={year}",
        arguments = listOf(navArgument("year") { type = NavType.IntType; defaultValue = -1 }),
    ) { entry ->
        // The stories, share sheet and year story cover the whole screen, so the
        // tab bar and mini player step aside while one of them is open.
        var immersive by remember { mutableStateOf(false) }
        bars.Show(tabs = !immersive, player = !immersive)
        // Wrapped opens the year story of a chosen year straight away (replayYearRoute).
        val year = entry.arguments?.getInt("year")?.takeIf { it > 0 }
        ReplayRoute(nav, onImmersive = { immersive = it }, openYear = year)
    }
    composable(Routes.Catchup.route) {
        bars.Show()
        CatchupScreen(
            onBack = { nav.popBackStack() },
            onBedtime = { nav.navigate(Routes.Bedtime.route) },
        )
    }
    composable(Routes.Bedtime.route) {
        bars.Hide()
        BedtimeScreen(onBack = { nav.popBackStack() })
    }
}

/** Settings and the pages that belong to them. */
private fun NavGraphBuilder.settings(nav: NavHostController, bars: BarsOverPages) {
    composable(Routes.Settings.route) {
        // Settings opens as an opaque full-screen dialog over the app, so the bottom bar,
        // mini player and glass backdrop step aside while it is shown.
        bars.Hide()
        SettingsScreen(nav)
    }
    composable(Routes.Drive.route) {
        // A page of Settings: like the others it has neither the tabs nor the player.
        bars.Hide()
        DriveScreen(nav)
    }
    composable(
        "${Routes.TvCompanion.route}?pairUri={pairUri}",
        arguments = listOf(navArgument("pairUri") { defaultValue = "" }),
    ) { entry ->
        bars.Show()
        val pairUri = entry.arguments?.getString("pairUri").orEmpty()
        TvCompanionScreen(
            onBack = { nav.popBackStack() },
            initialPairUri = pairUri.takeIf { it.isNotBlank() },
        )
    }
    composable(Routes.TvCompanion.route) {
        bars.Show()
        TvCompanionScreen(
            onBack = { nav.popBackStack() },
        )
    }
}

/** The extension store and the pages of one extension. */
private fun NavGraphBuilder.extensions(nav: NavHostController, bars: BarsOverPages) {
    composable(
        EXTENSION_STORE_PATTERN,
        arguments = listOf(
            navArgument("filter") {
                type = NavType.StringType
                defaultValue = ""
            },
        ),
    ) { entry ->
        // The store has its own bottom bar, so the app's tab bar and mini player are hidden.
        bars.Hide()
        ExtensionsScreen(
            onBack = { nav.popBackStack() },
            onOpenDetail = { id -> nav.navigate(extensionDetailRoute(id)) },
            onOpenApproval = { id -> nav.navigate(extensionApproveRoute(id)) },
            onOpenDangerousMode = { id -> nav.navigate(extensionDangerousRoute(id)) },
            initialFilter = entry.arguments?.getString("filter").orEmpty(),
        )
    }
    composable("${Routes.Extensions.route}/{extensionId}") { entry ->
        bars.Hide()
        val id = entry.arguments?.getString("extensionId").orEmpty()
        ExtensionDetailScreen(
            extensionId = id,
            onBack = { nav.popBackStack() },
            onOpenApproval = { pluginId -> nav.navigate(extensionApproveRoute(pluginId)) },
            onOpenDangerousMode = { pluginId -> nav.navigate(extensionDangerousRoute(pluginId)) },
            onOpenDebug = { pluginId -> nav.navigate(extensionDebugRoute(pluginId)) },
        )
    }
    composable("${Routes.Extensions.route}/{pluginId}/debug") { entry ->
        bars.Show()
        ExtensionDebugScreen(
            extensionId = entry.arguments?.getString("pluginId").orEmpty(),
            onBack = { nav.popBackStack() },
        )
    }
    composable("${Routes.Extensions.route}/{pluginId}/approve") { entry ->
        bars.Show()
        val id = entry.arguments?.getString("pluginId").orEmpty()
        val host = SpotishitPlugins.host
        if (host != null) {
            val approval = remember(host) { PluginApprovalStateHolder(host.catalog, host.trustStore) }
            PluginApprovalScreen(
                stateHolder = approval,
                pluginId = id,
                onBack = { nav.popBackStack() },
                onApproved = { nav.popBackStack() },
            )
        }
    }
    composable("${Routes.Extensions.route}/{pluginId}/dangerous") { entry ->
        bars.Show()
        val id = entry.arguments?.getString("pluginId").orEmpty()
        val host = SpotishitPlugins.host
        if (host != null) {
            val dangerous = remember(host) {
                DangerousModeStateHolder(host.catalog, host.trustStore, host.dangerousModeControl())
            }
            DangerousModeScreen(
                stateHolder = dangerous,
                pluginId = id,
                onBack = { nav.popBackStack() },
                onOpenApproval = { pluginId -> nav.navigate(extensionApproveRoute(pluginId)) },
            )
        }
    }
}
