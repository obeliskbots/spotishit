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

package com.music.spotui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.music.spotui.auto.CarDevice
import com.music.spotui.codes.SpotifyCodeHost
import com.music.spotui.connect.ConnectSheetHost
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.downloads.DownloadSheetHost
import com.music.spotui.share.ShareSheetHost
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionOverlays
import com.music.spotui.playlistedit.PlaylistEditHost
import com.music.spotui.playlisttools.PlaylistToolsHost
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.releases.NEW_RELEASES_ROUTE
import com.music.spotui.stream.SettingsHome
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.ui.accounts.AccountSwitchSheetHost
import com.music.spotui.ui.artist.ArtistsSheetHost
import com.music.spotui.ui.artist.CreditsSheetHost
import com.music.spotui.ui.components.CoveredBySheets
import com.music.spotui.ui.components.HomeEntryCornerTrace
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.hide.HiddenSongSheetHost
import com.music.spotui.ui.components.SaveSheetHost
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.components.SheetsAboveSearch
import com.music.spotui.ui.components.SongMenuHost
import com.music.spotui.ui.components.SongTapAskHost
import com.music.spotui.ui.components.SpotuiProfileHub
import com.music.spotui.ui.create.CreateFlowHost
import com.music.spotui.ui.radio.AddToRadioHost
import com.music.spotui.ui.smart.SmartFlowHost
import com.music.spotui.ui.extensions.ExtensionsViewModel
import com.music.spotui.ui.navigation.BottomChromeState
import com.music.spotui.ui.navigation.LocalBottomChrome
import com.music.spotui.ui.navigation.LocalPageSides
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.navigation.MainNavigationRail
import com.music.spotui.ui.navigation.rememberLastTab
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.PageSides
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.SidePanel
import com.music.spotui.ui.navigation.firstStartPage
import com.music.spotui.ui.navigation.openExtensionPage
import com.music.spotui.ui.nowplaying.DecorationsOverWindow
import com.music.spotui.ui.nowplaying.NowPlayingInPane
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.nowplaying.PaneBesidePage
import com.music.spotui.ui.nowplaying.besidePane
import com.music.spotui.ui.nowplaying.rememberPlayerCanvas
import com.music.spotui.ui.podcast.EpisodeReel
import com.music.spotui.ui.screens.FolderFlowHost
import com.music.spotui.ui.screens.QueueSheetHost
import com.music.spotui.ui.screens.QueueSheetState
import com.music.spotui.ui.screens.homeAmbienceStops
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.window.PaneMax
import com.music.spotui.ui.window.WindowLayout
import com.music.spotui.ui.window.navigationButtonsOver
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.AppNotice
import com.music.spotui.update.LocalNoticePill
import com.music.spotui.update.PageNotice
import com.music.spotui.update.rememberNoticePillState
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.vibes.CustomizeNavigation
import com.music.spotui.vibes.LibraryBackdrop
import com.music.spotui.vibes.PageStyles
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** Screens on which Vibes particles and decorations are never drawn. */
private val VIBE_FREE_ROUTES = setOf(
    Routes.Login.route,
    Routes.Onboarding.route,
    Routes.Setup.route,
    Routes.Permissions.route,
    Routes.DriveSetup.route,
    Routes.BedtimeSetup.route,
    Routes.Bedtime.route,
    Routes.Drive.route,
    Routes.Computer.route,
)

/** Screens that show the app's messages in a place of their own. The enlarged Now Playing pane does so too. */
private val OWN_NOTICE_ROUTES = setOf(Routes.Player.route, Routes.Previews.route, PlaylistPreviews.ROUTE, EpisodeReel.ROUTE)

/**
 * Root of the Compose UI and of the main activity. The navigation shell owns the bottom bars and the
 * app content. The account panel opens over that content and pushes it to the right; navigating to
 * another destination closes the panel.
 *
 * [widgetIntent] is the launch or new intent of MainActivity when it came
 * from a home screen widget; the matching screen is opened once, after the navigation graph exists.
 */
@Composable
fun App(
    widgetIntent: Intent? = null,
    extensionsRoute: String? = null,
    onExtensionsRouteConsumed: () -> Unit = {},
    externalExtensionIntent: Intent? = null,
    onExternalExtensionIntentConsumed: () -> Unit = {},
    pairUri: String? = null,
    onPairUriConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val inCar = remember { CarDevice.isCar(context) }
    val bottomBarState = rememberSaveable { mutableStateOf(!inCar && firstStartPage(context) == null) }
    val bottomBarPlayerState = rememberSaveable { mutableStateOf(bottomBarState.value) }
    val navController = rememberNavController()
    val page by navController.currentBackStackEntryAsState()
    val route = page?.destination?.route
    CustomizeNavigation(navController)
    val store = hiltViewModel<ExtensionsViewModel>().store
    ImportExtension(externalExtensionIntent, onExternalExtensionIntentConsumed, store)
    OpenFromOutside(navController, page, widgetIntent, extensionsRoute, onExtensionsRouteConsumed, pairUri, onPairUriConsumed)
    WatchExtensions(store, navController)

    val panel = remember { ProfilePanel() }
    // The profile panel holds its account and refresh callback in memory only.
    HiddenUiRelease.KeepWhile(panel.open, "profile panel")
    // Added when the panel opens, so that it comes before the handlers of the pages behind it.
    if (panel.open) BackHandler { panel.open = false }
    LaunchedEffect(route) { panel.open = false }

    when (route) {
        Routes.Home.route, Routes.Search.route, Routes.Library.route -> bottomBarState.value = !inCar
        Routes.Album.route -> bottomBarState.value = false
    }

    // The bottom chrome height is measured by the navigation bar and read by every
    // scrolling screen, so the state is shared across the whole shell.
    val bottomChrome = remember { BottomChromeState() }
    // In-window sheets opened by any screen are drawn above the screens by InWindowSheetHost.
    val sheetCover = remember { SheetCover() }
    sheetCover.hostView = LocalView.current
    StatusBarIcons(route)
    NavigationButtons(overTabs = bottomBarState.value && route != Routes.Player.route, sheetCover)
    CompositionLocalProvider(
        LocalBottomChrome provides bottomChrome,
        LocalDensity provides chosenTextSize(),
        LocalNoticePill provides rememberNoticePillState(),
        LocalSheetCover provides sheetCover,
    ) {
        val layout = windowLayout()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val windowWidth = maxWidth
            BesidePanel(panel, if (layout.wide || layout.lowLandscape) PaneMax else windowWidth * 0.92f, navController, sheetCover) {
                // Everything a sheet covers: hidden from accessibility services and keyboard focus
                // while an in-window sheet is open.
                CoveredBySheets(sheetCover, Modifier.fillMaxSize()) {
                    val sides = PageSides.remember(layout)
                    Pages(navController, route, windowWidth, layout, sides, bottomBarState, bottomBarPlayerState) { account ->
                        panel.account = account
                        panel.open = true
                    }
                    OverPages(navController, route, tabs = bottomBarState.value, bottomChrome, sides)
                }
            }
            SheetsOverAll(navController, route, sheetCover)
        }
    }
    InstallSheet(store)
}

/** The density with the text size chosen in the Customize editor and what the chosen font needs to fit. */
@Composable
private fun chosenTextSize(): Density {
    val overlayState by ExtensionOverlays.state.collectAsState()
    val base = LocalDensity.current
    val textScale = overlayState.textScale * AppFonts.scale
    return remember(base, textScale) { Density(base.density, base.fontScale * textScale) }
}

/** The account panel: whether it is open, and for whom. */
@Stable
private class ProfilePanel {
    var open by mutableStateOf(false)
    var account by mutableStateOf(AccountModel())
}

/** The app's [content] with the account [panel], [width] wide, that pushes it to the right while it is open. */
@Composable
private fun BesidePanel(panel: ProfilePanel, width: Dp, navController: NavHostController, sheetCover: SheetCover, content: @Composable () -> Unit) {
    // The slide position is read only during layout and drawing, so the panel's slide does
    // not recompose the whole shell on every frame.
    val contentOffset = animateDpAsState(
        targetValue = if (panel.open) width else 0.dp,
        animationSpec = tween(330),
        label = "spotui-profile-panel-push",
    )
    val openness: () -> Float = {
        if (width == 0.dp) 0f else (contentOffset.value / width).coerceIn(0f, 1f)
    }
    val panelShown by remember(width) { derivedStateOf { openness() > 0.001f } }

    // Like the shipped shell, the panel is composed before the content and the
    // content (with the dismiss scrim inside it) comes after, so panel rows are the
    // first focusable items and receive taps, keys and focus.
    if (panel.open || panelShown) PanelRows(panel, width, navController, sheetCover)
    Box(
        Modifier
            .offset { IntOffset(contentOffset.value.roundToPx(), 0) }
            .fillMaxSize(),
    ) {
        content()
        // The scrim covers only the content region, so a tap on the visible
        // strip beside the panel closes it. It is drawn after the content.
        if (panel.open) PanelScrim(openness) { panel.open = false }
    }
}

/** The rows of the account [panel]. Each closes it and opens its page. */
@Composable
private fun PanelRows(panel: ProfilePanel, width: Dp, navController: NavHostController, sheetCover: SheetCover) {
    SpotuiProfileHub(
        account = panel.account,
        onSettings = {
            panel.open = false
            navController.navigate(Routes.Settings.route)
        },
        onAppearance = {
            panel.open = false
            SettingsHome.startAt("Appearance")
            navController.navigate(Routes.Settings.route)
        },
        onTv = {
            panel.open = false
            navController.navigate(Routes.TvCompanion.route)
        },
        onExtensions = {
            panel.open = false
            // With one extension to fix its page opens over the store, so Back leads to
            // the store; with several, the Installed tab lists them first.
            val issues = ExtensionIssues.dotIssues.value
            when (issues.size) {
                0 -> navController.navigate(Routes.Extensions.route)
                1 -> navController.openExtensionPage(issues[0].id)
                else -> navController.navigate("${Routes.Extensions.route}?filter=installed")
            }
        },
        onHistory = {
            panel.open = false
            navController.navigate(Routes.History.route)
        },
        onCatchup = {
            panel.open = false
            navController.navigate(Routes.Catchup.route)
        },
        onAbout = {
            panel.open = false
            SettingsHome.startAt("About")
            navController.navigate(Routes.Settings.route)
        },
        onAccount = {
            panel.open = false
            // The sidebar opens the account page directly; Back from it returns here.
            SettingsHome.startAt("Account")
            navController.navigate(Routes.Settings.route)
        },
        // While a sheet opened from the panel covers it, the panel is left out of the
        // accessibility tree, as the content region is by CoveredBySheets.
        modifier = Modifier.width(width).then(
            if (sheetCover.open) Modifier.clearAndSetSemantics { } else Modifier,
        ),
    )
}

@Composable
private fun PanelScrim(openness: () -> Float, onClose: () -> Unit) {
    // A translucent black scrim never matches a Look surface colour, so it is drawn as a
    // plain rectangle; its strength follows the slide in the draw phase.
    Box(
        Modifier.fillMaxSize().drawBehind {
            drawRect(Color.Black.copy(alpha = openness() * 0.48f))
        }.clickable(
            role = Role.Button,
            onClickLabel = "Close profile panel",
            onClick = onClose,
        ),
    )
}

/**
 * The pages with the mini player and the tabs, and Now Playing beside them in a wide window. A low window
 * (a phone on its side, a car head unit) has both in a panel at its side, or, when it is too narrow for that,
 * the tabs as a rail and the mini player at the bottom. Other windows have the bottom tab bar.
 */
@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
private fun Pages(
    navController: NavHostController,
    route: String?,
    windowWidth: Dp,
    layout: WindowLayout,
    sides: PageSides,
    bottomBarState: MutableState<Boolean>,
    bottomBarPlayerState: MutableState<Boolean>,
    onOpenPanel: (AccountModel) -> Unit,
) {
    val lastTab = rememberLastTab()
    val canvas = rememberUpdatedState(rememberPlayerCanvas(onPlayer = route == Routes.Player.route || NowPlayingPane.shown || NowPlayingPane.seen))
    PaneBesidePage(
        nav = navController,
        windowWidth = windowWidth,
        pane = { NowPlayingInPane(navController, canvas.value) },
    ) {
        Row(Modifier.fillMaxSize()) {
            if (layout.lowLandscape && !layout.sidePanel) {
                MainNavigationRail(navController = navController, bottomBarState = bottomBarState, lastTab = lastTab)
            }
            Scaffold(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (!layout.sidePanel) MainBottomNavigation(
                        navController = navController,
                        bottomBarState = bottomBarState,
                        bottomBarPlayerState = bottomBarPlayerState,
                        showTabs = !layout.lowLandscape,
                        lastTab = lastTab,
                    )
                },
            ) {
                CompositionLocalProvider(LocalPageSides provides sides) {
                    MyNavHost(
                        navHostController = navController,
                        bottomBarState = bottomBarState,
                        bottomBarPlayerState = bottomBarPlayerState,
                        canvas = canvas,
                        onOpenProfilePanel = onOpenPanel,
                    )
                }
            }
        }
        if (layout.sidePanel) {
            SidePanel(navController, bottomBarState, bottomBarPlayerState, sides.panel, sides.start, Modifier.align(Alignment.CenterStart), lastTab)
        }
    }
}

/** What lies over the pages and below the sheets: decorations, messages and the steps that several pages open. */
@Composable
private fun BoxScope.OverPages(navController: NavHostController, route: String?, tabs: Boolean, chrome: BottomChromeState, sides: PageSides) {
    // Vibes particles and decorations sit above the screens and below notices. They take
    // no touches and are left out of sign-in and first-start screens.
    if (route != null && route !in VIBE_FREE_ROUTES) {
        DecorationsOverWindow(onPlayer = route == Routes.Player.route)
    }

    if (route !in OWN_NOTICE_ROUTES && !NowPlayingPane.fillsWindow) {
        // Messages shown in their own window, above dialogs and sheets, use the height of
        // the bars, also on a page that hides them.
        val chromePx = with(LocalDensity.current) { chrome.height.roundToPx() }
        SideEffect { AppNotice.hostInsetPx = chromePx }
        Box(Modifier.fillMaxSize().besidePane().padding(start = if (tabs) sides.panel else sides.start, end = sides.end)) {
            PageNotice(if (tabs) chrome.height else chrome.pageBar.takeIf { it > 0.dp })
        }
    }

    // The height above stays in use on the other screens, so messages over their sheets
    // appear in the same place as everywhere else.

    if (route == Routes.Home.route) {
        HomeEntryCornerTrace()
    }

    CreateFlowHost(navController)
    // Smart playlists: choosing one, their rules, and their menu steps.
    SmartFlowHost(navController)
    // Library folders: their menu, and the create, rename, move and delete steps.
    FolderFlowHost()
    // Spotify Codes: the code sheet and the scanner, opened from menus and Search.
    SpotifyCodeHost()
    // Playlist editing pages (Add songs, Edit) opened from a playlist's header.
    PlaylistEditHost()
    // Merging, exporting and cleaning up playlists, opened from their menus.
    PlaylistToolsHost()
}

/** The sheets that any page can open, above everything else. */
@Composable
private fun SheetsOverAll(navController: NavHostController, route: String?, sheetCover: SheetCover) {
    // Sheets that screens and the profile panel open through AppModalBottomSheet, above
    // everything else. The host sits outside the content region, which slides aside while the
    // panel is open, so a sheet opened from the panel (Data saver) covers the whole window and
    // stays reachable instead of being drawn beside the panel under the scrim.
    InWindowSheetHost(sheetCover)
    SheetsAboveSearch(sheetCover)
    // The sheet of the save buttons, shared by every screen, the Now Playing bar and Search.
    SaveSheetHost()
    // The menu of a song in Search.
    SongMenuHost(navController, route)
    // What is offered after a song was hidden in a list made for the listener.
    HiddenSongSheetHost(route)
    // Optional choice sheet when tapping a song in a list.
    SongTapAskHost()
    // The artists of a song, when it has several.
    ArtistsSheetHost(navController)
    CreditsSheetHost(navController)
    AccountSwitchSheetHost(navController)
    // Where the music plays, opened from the device mark of the mini player and Now Playing.
    ConnectSheetHost()
    // The songs of a list that is downloaded, opened from the download marks of lists and songs.
    DownloadSheetHost()
    // The queue, opened from Now Playing and from "Added to queue". It closes with its page.
    QueueSheetHost()
    // Adding artists and songs to a radio, opened from the radio's menu and from the queue.
    AddToRadioHost()
    // Share sheet for songs, lyrics, lyric videos, albums, artists, playlists, shows, and episodes.
    ShareSheetHost()
    // Listen together (Jam) sheets, invite confirmations, and join notifications.
    com.music.spotui.room.RoomSheetHost()
    DisposableEffect(route) { onDispose { QueueSheetState.close() } }
}

/** Pages that begin with the plain background of the theme, by the first part of their address. */
private val PLAIN_PAGES = setOf(
    Routes.Search.route,
    Routes.History.route,
    Routes.DebugLog.route,
    Routes.Category.route,
    Routes.Radio.route,
    Routes.Servers.route,
    NEW_RELEASES_ROUTE,
)

/**
 * Shows the phone's status bar icons in black over a light page. The icons stay white over a glow
 * or a cover's colour, on Now Playing and in the Customize editor, which are dark at the top.
 */
@Composable
private fun StatusBarIcons(route: String?) {
    val view = LocalView.current
    val glow = homeAmbienceStops().first().second
    val page = route?.substringBefore('/')?.substringBefore('?')
    val top = when (page) {
        Routes.Home.route -> glow
        Routes.Library.route -> when (PageStyles.current.libraryBackdrop) {
            LibraryBackdrop.GLOW -> glow
            LibraryBackdrop.PLAIN -> AppBackground
            else -> null
        }
        in PLAIN_PAGES -> AppBackground
        else -> null
    }
    val black = CustomizeMode.ui == null && !NowPlayingPane.fillsWindow && top != null && top.luminance() > 0.45f
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window ?: return
    SideEffect { WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = black }
}

/**
 * Shows Android's navigation buttons in black over a light sheet or tab bar. The pages without the
 * tab bar, such as Now Playing, Settings and the first start, are dark at the bottom.
 */
@Composable
internal fun NavigationButtons(overTabs: Boolean, sheets: SheetCover) {
    val view = LocalView.current
    val sheet = sheets.topColor
    val bottom = when {
        sheet != null -> sheet
        overTabs && CustomizeMode.ui == null && !NowPlayingPane.fillsWindow -> AppBackground
        else -> Color.Black
    }
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window ?: return
    SideEffect { window.navigationButtonsOver(bottom.toArgb()) }
}
