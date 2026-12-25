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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookGlass
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PlayerMotion
import com.music.spotui.ui.AppWindow
import com.music.spotui.ui.components.MiniPlayer
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.onboarding.FitOrScroll
import com.music.spotui.ui.screens.PlayerPull
import com.music.spotui.ui.screens.beneathPlayer
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.tabBounce

/** One shared source for every tab: it records no interactions, so it holds no state of its own. */
private val NoRipple = NoRippleInteractionSource()

/** Width of the side rail, including its divider. */
private val RailWidth: Dp = 88.dp

/**
 * The tabs in display order: the default set, changed by [Controls.tabs] and then [LookUi.tabs],
 * without Liked Songs while Spotify is switched off.
 */
@Composable
private fun rememberTabs(): List<Routes> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val overlayState by com.music.spotui.extensions.ExtensionOverlays.state.collectAsState()
    val spotifyOn = com.music.spotui.modes.AppModes.spotifyEnabled(context)
    // Counts changes of the tabs in Settings and of the bar's style: a split bar puts Search last.
    val style = com.music.spotui.stream.Restyle.count()
    return androidx.compose.runtime.remember(overlayState.navOrder, spotifyOn, style) {
        LookUi.tabs(Controls.tabs(listOf(Routes.Home, Routes.Search, Routes.Library)))
            .filter { spotifyOn || it != Routes.Liked }
    }
}

/**
 * Bottom navigation bar with the mini player above it, or beside it in a wide window ([BarsBeside]).
 *
 * The bar is shown while [bottomBarState] is true and Now Playing does not cover it. The tab list is passed
 * through [Controls.tabs] and then [LookUi.tabs] before it is laid out. The
 * mini player appears while [bottomBarPlayerState] is true and Now Playing is not open as a pane.
 * With [showTabs] false (the side rail layout) only the mini player is shown.
 */
@Composable
fun MainBottomNavigation(
    navController: NavHostController,
    bottomBarState: MutableState<Boolean>,
    bottomBarPlayerState: MutableState<Boolean>,
    showTabs: Boolean = true,
) {
    val tabs = rememberTabs()
    AppWindow.nav(navController)
    val navStack by navController.currentBackStackEntryAsState()
    val route = navStack?.destination?.route
    val onPlayer = route == Routes.Player.route
    val currentTab = currentTab(route, tabs)
    // Now Playing covers the bars. While it moves they are seen where it is not.
    val barVisible = bottomBarState.value && (!onPlayer || PlayerPull.pulled)
    val layout = windowLayout()
    val chrome = LocalBottomChrome.current
    val density = LocalDensity.current

    // The mini player leaves out its drop shadow while the tab bar sits right under it.
    // Reporting bar visibility lets LookUi drop glass backdrop RenderNodes on full-screen routes.
    SideEffect {
        LookUi.miniOverTabs(showTabs && !layout.wide)
        LookUi.chromeVisible(barVisible)
    }

    // Reports zero once the shell leaves the composition, so screens drop the inset and glass layers.
    DisposableEffect(chrome) {
        onDispose {
            chrome.report(0.dp)
            LookUi.chromeVisible(false)
        }
    }

    AnimatedVisibility(
        visible = barVisible,
        modifier = Modifier.beneathPlayer(),
        enter = PlayerMotion.enter(null, { it: Int -> it }, 1, null),
        exit = if (onPlayer) ExitTransition.None else PlayerMotion.exit(null, { it: Int -> it }, 1, null),
    ) {
        val stripBackground = ZiroBackground
        val stripBrush = androidx.compose.runtime.remember(stripBackground, com.music.spotui.stream.Restyle.count()) {
            LookUi.strip(
                Brush.verticalGradient(
                    colors = LookGlass.stripAlphas(1f).map { stripBackground.copy(alpha = it) },
                    startY = 0f,
                ),
            )
        }
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                // Measured after every layout pass, so the value follows the mini player
                // appearing, the Look's bar height and the split Search bubble.
                .onSizeChanged { size -> chrome.report(with(density) { size.height.toDp() }) }
                .fillMaxWidth()
                .background(
                    // The gradient starts fully transparent, so it has no visible top edge
                    // above the mini player or the bar (stops from LookGlass.stripAlphas).
                    brush = stripBrush,
                )
                .navigationBarsPadding(),
        ) {
            // While Spotify Catchup sends a play, its bar takes the mini player's place. Catchup
            // runs only while Spotishit plays nothing, so no song controls are hidden that matter.
            val catchup by com.music.spotui.playcount.SpotifyCatchup.state.collectAsState()
            val onCatchupPage = route == Routes.Catchup.route
            val catchupShown = catchup.active && !onCatchupPage
            val miniShown = bottomBarPlayerState.value && !catchupShown && !NowPlayingPane.shown
            val songBar: @Composable (MiniFrame) -> Unit = { frame ->
                AnimatedVisibility(
                    visible = catchupShown,
                    enter = PlayerMotion.enterMini(null, { it: Int -> it }, 1, null),
                    exit = PlayerMotion.exitMini(null, { it: Int -> it }, 1, null),
                ) {
                    com.music.spotui.playcount.CatchupBar(
                        snapshot = catchup,
                        frame = frame,
                        onOpen = {
                            navController.navigate(Routes.Catchup.route) { launchSingleTop = true }
                        },
                    )
                }
                AnimatedVisibility(
                    visible = miniShown,
                    enter = PlayerMotion.enterMini(null, { it: Int -> it }, 1, null),
                    exit = PlayerMotion.exitMini(null, { it: Int -> it }, 1, null),
                ) {
                    Box(Modifier.customizePart(Part.MINI)) { MiniPlayer(navController, frame) }
                }
            }
            if (layout.wide) {
                BarsBeside(
                    layout,
                    songBar = songBar.takeIf { catchupShown || miniShown },
                    tabBar = { modifier -> TabBar(navController, tabs, currentTab, modifier) },
                )
            } else {
                Column(
                    verticalArrangement = Arrangement.Top,
                    horizontalAlignment = Alignment.Start,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    songBar(MiniFrame.ofLook())
                    if (showTabs) {
                        LookUi.wideBar(0f)
                        TabBar(
                            navController,
                            tabs,
                            currentTab,
                            Modifier
                                .height(LookUi.navHeight(56.dp.value).dp)
                                .padding(horizontal = LookUi.navSide(18.dp.value).dp, vertical = 0.dp)
                                .fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/** The tab bar in the chosen look; [modifier] gives it its size. */
@Composable
private fun TabBar(navController: NavHostController, tabs: List<Routes>, current: String?, modifier: Modifier) {
    NavigationBar(
        modifier = modifier.let(LookUi::nav).customizePart(Part.TABS),
        containerColor = Color.Transparent,
        windowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        NavigationItems(navController, tabs, current)
    }
}

/**
 * The tabs as a vertical rail on the left edge, used in short landscape windows
 * ([com.music.spotui.ui.window.WindowLayout.lowLandscape]).
 * It follows [bottomBarState] like the bottom bar, so it is hidden on the same screens (Now
 * Playing, onboarding, sign-in and other full-screen pages). Each tab is a large target with its
 * icon above its label; the column scrolls when the window is too short for every tab.
 */
@Composable
fun MainNavigationRail(navController: NavHostController, bottomBarState: MutableState<Boolean>) {
    val tabs = rememberTabs()
    AppWindow.nav(navController)
    val navStack by navController.currentBackStackEntryAsState()
    val route = navStack?.destination?.route
    val current = currentTab(route, tabs)
    AnimatedVisibility(
        visible = bottomBarState.value && route != Routes.Player.route,
        enter = fadeIn(tween(220)) + expandHorizontally(tween(260), expandFrom = Alignment.Start),
        exit = fadeOut(tween(160)) + shrinkHorizontally(tween(220), shrinkTowards = Alignment.Start),
    ) {
        Row(Modifier.fillMaxHeight().background(ZiroBackground)) {
            FitOrScroll(
                modifier = Modifier
                    .width(RailWidth - 1.dp)
                    .fillMaxHeight()
                    .windowInsetsPadding(
                        WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
                    )
                    .padding(vertical = 8.dp),
                centred = true,
            ) {
                tabs.forEachIndexed { index, tab ->
                    if (index > 0) Spacer(Modifier.height(6.dp))
                    RailItem(tab, selected = current == tab.route) {
                        navigateToRootTab(navController, tab.route)
                    }
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(ZiroOutline.copy(alpha = 0.35f)))
        }
    }
}

/** One rail tab: icon over label on a rounded highlight when it is the current tab. */
@Composable
private fun RailItem(tab: Routes, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) {
        Color(LookUi.navOn(ZiroTextPrimary.value.toLong()).toULong())
    } else {
        Color(LookUi.navOff(ZiroTextSecondary.value.toLong()).toULong())
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(RailWidth - 13.dp)
            .heightIn(min = 60.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) ZiroAccent.copy(alpha = 0.16f) else Color.Transparent)
            .selectable(
                selected = selected,
                interactionSource = NoRipple,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Icon(
            painter = painterResource(if (selected) tab.openIcon else tab.icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(26.dp).tabBounce(selected),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = tab.label,
            color = tint,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The tab shown as chosen while [route] is open: the tab itself, or on a page inside a tab, such
 * as a playlist, the tab it was opened from. It is remembered while the bars are hidden when this
 * is called outside of what hides them.
 */
@Composable
private fun currentTab(route: String?, tabs: List<Routes>): String? {
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val current = if (tabs.any { it.route == route }) route else last
    SideEffect { last = current }
    return current
}

/** One bottom navigation item per tab, with the [current] one selected. */
@Composable
internal fun RowScope.NavigationItems(navController: NavHostController, tabs: List<Routes>, current: String?) {
    LookUi.route(tabs, current)

    tabs.forEach { routes ->
        val selected = current == routes.route
        val colors = NavigationBarItemDefaults.colors(
            selectedIconColor = Color(LookUi.navOn(ZiroTextPrimary.value.toLong()).toULong()),
            selectedTextColor = Color.Transparent,
            indicatorColor = Color.Transparent,
            unselectedIconColor = Color(LookUi.navOff(ZiroTextSecondary.value.toLong()).toULong()),
            unselectedTextColor = Color.Transparent,
            disabledIconColor = Color.Transparent,
            disabledTextColor = Color.Transparent,
        )
        NavigationBarItem(
            selected = selected,
            onClick = { navigateToRootTab(navController, routes.route) },
            icon = {
                Icon(
                    painter = painterResource(if (selected) routes.openIcon else routes.icon),
                    // Looks that hide unselected labels leave this string as the
                    // only description of the tab, so it must name the tab.
                    contentDescription = routes.label,
                    // The icon bounces when its tab is chosen, if that is on in Vibes.
                    modifier = Modifier.tabBounce(selected),
                )
            },
            modifier = LookUi.item(routes, this),
            // Tabs stay enabled so Material3 paints the icon and routes the tap.
            // The tap ripple is suppressed by NoRippleInteractionSource and the
            // selection marker is drawn by LookUi, so nothing else shows.
            enabled = true,
            label = if (LookUi.label(routes)) tabLabel(routes, selected) else null,
            alwaysShowLabel = LookUi.labels(true),
            colors = colors,
            interactionSource = NoRipple,
        )
    }
}

/**
 * Places a tab's name closer under its icon than Material does, and lets it end as far below its
 * baseline as the icon begins below its own top. Material centres icon and name together, so what
 * is seen of them stands in the middle of the bar.
 */
private fun Modifier.underTabIcon(): Modifier = layout { measurable, constraints ->
    val name = measurable.measure(constraints)
    val raised = 6.dp.roundToPx()
    layout(name.width, name[FirstBaseline] - raised + 1.5.dp.roundToPx()) { name.place(0, -raised) }
}

/** Label text for a tab: the selected colour when the tab is current, the muted colour otherwise. */
@Composable
private fun tabLabel(routes: Routes, selected: Boolean): @Composable () -> Unit = {
    val color = if (selected) LookUi.navOn(ZiroTextPrimary.value.toLong()) else LookUi.navOff(ZiroTextSecondary.value.toLong())
    // The bar has a fixed height. With large text the name grows within its line, which keeps
    // its height, so it does not push the icon out of the bar.
    with(LocalDensity.current) {
        Text(
            text = routes.label,
            modifier = Modifier.underTabIcon(),
            color = Color(color.toULong()),
            fontSize = minOf(11.sp.toPx(), 14.dp.toPx()).toSp(),
            lineHeight = 16.dp.toSp(),
            maxLines = 1,
        )
    }
}

/**
 * Moves to a root tab. Nothing happens when the tab is already current. An
 * existing entry for the tab is popped back to; otherwise the tab is pushed
 * above the start destination, without saving or restoring the state of the
 * tabs it replaces.
 */
internal fun navigateToRootTab(navController: NavController, targetRoute: String) {
    if (navController.currentDestination?.route == targetRoute || navController.popBackStack(targetRoute, false, false)) return
    navController.navigate(targetRoute) {
        popUpTo(with(NavGraph) { navController.graph.findStartDestination() }.id) {
            this.saveState = false
        }
        launchSingleTop = true
        restoreState = false
    }
}
