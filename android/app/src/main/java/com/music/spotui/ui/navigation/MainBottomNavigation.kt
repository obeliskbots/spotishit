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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.desk.Desk
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PlayerMotion
import com.music.spotui.ui.components.MiniPlayer
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Bottom navigation bar with the mini player above it.
 *
 * The bar is shown or hidden through [Desk.bar]. The tab list is passed
 * through [Controls.tabs] and then [LookUi.tabs] before it is laid out. The
 * mini player appears above the bar while [bottomBarPlayerState] is true.
 */
@Composable
fun MainBottomNavigation(
    navController: NavHostController,
    bottomBarState: MutableState<Boolean>,
    bottomBarPlayerState: MutableState<Boolean>,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val overlayState by com.music.spotui.extensions.ExtensionOverlays.state.collectAsState()
    val spotifyOn = com.music.spotui.modes.AppModes.spotifyEnabled(context)
    val tabs: List<Routes> = androidx.compose.runtime.remember(overlayState.navOrder, spotifyOn) {
        LookUi.tabs(
            Controls.tabs(listOf(Routes.Home, Routes.Search, Routes.Library)),
        ).map { it as Routes }.filter { spotifyOn || it != Routes.Liked }
    }
    Desk.nav(navController)
    val barVisible = Desk.bar(bottomBarState.value)
    val chrome = LocalBottomChrome.current
    val density = LocalDensity.current

    // Reports zero once the bar leaves the composition, so screens drop the inset.
    DisposableEffect(chrome) {
        onDispose { chrome.report(0.dp) }
    }

    AnimatedVisibility(
        visible = barVisible,
        enter = PlayerMotion.enter(null, { it: Int -> it }, 1, null),
        exit = PlayerMotion.exit(null, { it: Int -> it }, 1, null),
    ) {
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                // Measured after every layout pass, so the value follows the mini player
                // appearing, the Look's bar height and the split Search bubble.
                .onSizeChanged { size -> chrome.report(with(density) { size.height.toDp() }) }
                .fillMaxWidth()
                .background(
                    brush = LookUi.strip(
                        Brush.verticalGradient(
                            colors = listOf(
                                ZiroBackground.copy(alpha = 0.55f),
                                ZiroBackground.copy(alpha = 0.88f),
                            ),
                            startY = 0f,
                        ),
                    ) as Brush,
                )
                .navigationBarsPadding(),
        ) {
            Column(
                verticalArrangement = Arrangement.Top,
                horizontalAlignment = Alignment.Start,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AnimatedVisibility(
                    visible = bottomBarPlayerState.value,
                    enter = PlayerMotion.enterMini(null, { it: Int -> it }, 1, null),
                    exit = PlayerMotion.exitMini(null, { it: Int -> it }, 1, null),
                ) {
                    MiniPlayer(navController)
                }

                NavigationBar(
                    modifier = Modifier
                        .height(LookUi.navHeight(56.dp.value).dp)
                        .padding(horizontal = LookUi.navSide(18.dp.value).dp, vertical = 0.dp)
                        .fillMaxWidth()
                        .let { LookUi.nav(it) as Modifier },
                    containerColor = Color.Transparent,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    NavigationItems(navController, tabs)
                }
            }
        }
    }
}

/**
 * One bottom navigation item per tab. The tab whose route matches the
 * current back stack entry is selected.
 */
@Composable
private fun RowScope.NavigationItems(navController: NavHostController, tabs: List<Routes>) {
    val navStack by navController.currentBackStackEntryAsState()
    val route = navStack?.destination?.route
    LookUi.route(tabs, route)

    tabs.forEach { routes ->
        val selected = route == routes.route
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
            onClick = { navigateToRootTab(navController, route, routes.route) },
            icon = {
                Icon(
                    painter = painterResource(routes.icon),
                    // Looks that hide unselected labels leave this string as the
                    // only description of the tab, so it must name the tab.
                    contentDescription = routes.label,
                )
            },
            modifier = LookUi.item(routes, this) as Modifier,
            // Tabs stay enabled so Material3 paints the icon and routes the tap.
            // The tap ripple is suppressed by NoRippleInteractionSource and the
            // selection marker is drawn by LookUi, so nothing else shows.
            enabled = true,
            label = LookUi.label(routes, tabLabel(routes, selected), selected)
                as (@Composable () -> Unit)?,
            alwaysShowLabel = LookUi.labels(true),
            colors = colors,
            interactionSource = NoRippleInteractionSource(),
        )
    }
}

/** Label text for a tab: the selected colour when the tab is current, the muted colour otherwise. */
@Composable
private fun tabLabel(routes: Routes, selected: Boolean): @Composable () -> Unit = {
    if (selected) {
        Text(
            text = routes.label,
            color = Color(LookUi.navOn(ZiroTextPrimary.value.toLong()).toULong()),
            fontSize = 11.sp,
        )
    } else {
        Text(
            text = routes.label,
            color = Color(LookUi.navOff(ZiroTextSecondary.value.toLong()).toULong()),
            fontSize = 11.sp,
        )
    }
}

/**
 * Moves to a root tab. Nothing happens when the tab is already current. An
 * existing entry for the tab is popped back to; otherwise the tab is pushed
 * above the start destination, without saving or restoring the state of the
 * tabs it replaces.
 */
private fun navigateToRootTab(navController: NavHostController, currentRoute: String?, targetRoute: String) {
    if (currentRoute == targetRoute || navController.popBackStack(targetRoute, false, false)) return
    navController.navigate(targetRoute) {
        popUpTo(with(NavGraph) { navController.graph.findStartDestination() }.id) {
            this.saveState = false
        }
        launchSingleTop = true
        restoreState = false
    }
}
