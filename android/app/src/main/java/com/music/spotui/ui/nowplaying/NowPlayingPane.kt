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

package com.music.spotui.ui.nowplaying

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.navigation.NavController
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.window.PaneGap
import com.music.spotui.ui.window.windowLayoutOf
import com.music.spotui.update.AppNotice
import com.music.spotui.vibes.CustomizeMode

/**
 * Opens Now Playing, and keeps its state while it is a pane.
 *
 * In a window with room for it ([com.music.spotui.ui.window.WindowLayout.hasPane]) Now Playing is a
 * pane beside the page, which the listener can enlarge to the whole window. In any other window it
 * is a page of the navigation graph ([Routes.Player]). When the window changes, an open Now Playing
 * moves from one place to the other.
 */
object NowPlayingPane {
    private const val PREFS = "spotishit_now_playing"
    private const val ENLARGED = "enlarged"

    /** Whether the window has room for the pane. */
    internal var fits by mutableStateOf(false)
        private set

    private var open by mutableStateOf(false)

    /** Whether the open pane fills the window. */
    var enlarged by mutableStateOf(false)
        private set

    /** Counts how often the pane was opened. */
    internal var openings by mutableIntStateOf(0)
        private set

    /** Whether Now Playing shows the lyrics on the full screen; they take the whole window. */
    internal val lyricsOpen = mutableStateOf(false)
    internal var lyrics by lyricsOpen
        private set

    /** Whether the pane is on screen. The Customize editor shows Now Playing as a page instead. */
    val shown: Boolean get() = open && fits && !CustomizeMode.open

    /** Whether any of the pane is seen, which it also is on its way out. */
    var seen by mutableStateOf(false)
        internal set

    /** Whether the pane is on screen and covers the page. */
    val fillsWindow: Boolean get() = shown && (enlarged || lyrics)

    /** The width in pixels that the pane takes from the page beside it, for pages built of views. */
    @JvmStatic
    fun besidePage(context: Context): Int {
        if (!shown || fillsWindow) return 0
        return ((windowLayoutOf(context).paneWidth + PaneGap * 2).value * context.resources.displayMetrics.density).toInt()
    }

    /** The height in pixels of the bars below the page beside the pane, or 0 without a pane there. */
    @JvmStatic
    fun barsBesidePane(context: Context): Int = if (besidePage(context) > 0) AppNotice.hostInsetPx else 0

    /** Opens Now Playing in the place the window has for it. Every way to Now Playing leads here. */
    @JvmStatic
    fun show(nav: NavController) {
        if (open) return
        lyrics = false
        if (fits) {
            open(nav.context)
        } else if (nav.currentDestination?.route != Routes.Player.route) {
            PageBehind.take(nav)
            nav.navigate(Routes.Player.route)
        }
    }

    private fun open(context: Context) {
        enlarged = prefs(context).getBoolean(ENLARGED, false)
        openings++
        open = true
    }

    /** Closes the pane. Returns true, as leaving a page does when there is a page to go back to. */
    internal fun close(): Boolean {
        open = false
        lyrics = false
        return true
    }

    /** Enlarges the pane or makes it a pane again, and opens it in that size from now on. */
    internal fun resize(context: Context) {
        enlarged = !enlarged
        prefs(context).edit().putBoolean(ENLARGED, enlarged).apply()
    }

    /** Uncovers the page beside the pane, for a page that was opened from the enlarged pane. */
    internal fun uncover() {
        enlarged = false
        lyrics = false
    }

    /** Shows Now Playing as the pane instead of as the page [nav] is on. */
    internal fun replacePage(nav: NavController) {
        if (!open) open(nav.context)
        nav.popBackStack(Routes.Player.route, inclusive = true)
    }

    /** Shows Now Playing as a page instead of as the pane, which the window has no room for. */
    private fun becomePage(nav: NavController) {
        open = false
        if (nav.currentDestination?.route != Routes.Player.route) nav.navigate(Routes.Player.route)
    }

    /** Lets the pane follow the window, where [fits] tells whether it has room, and the pages of [nav]. */
    @Composable
    internal fun Follow(nav: NavController, fits: Boolean) {
        // Android can end the app in the background; the pane is then open again on return.
        var savedOpen by rememberSaveable { mutableStateOf(false) }
        var savedLyrics by rememberSaveable { mutableStateOf(false) }
        SideEffect { this.fits = fits }
        LaunchedEffect(Unit) {
            if (savedOpen && !open) {
                open(nav.context)
                lyrics = savedLyrics
            }
            snapshotFlow { open to (open && lyrics) }.collect { (isOpen, withLyrics) ->
                savedOpen = isOpen
                savedLyrics = withLyrics
            }
        }
        LaunchedEffect(fits) {
            if (open && !fits) becomePage(nav)
        }
        LaunchedEffect(nav) {
            var last = nav.currentBackStackEntry?.id
            nav.currentBackStackEntryFlow.collect { entry ->
                if (last != null && entry.id != last && fillsWindow) uncover()
                if (entry.destination.route in FIRST_START) close()
                last = entry.id
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The pages of sign-in and the first start, which stand alone. */
    private val FIRST_START = setOf(
        Routes.Login.route,
        Routes.Onboarding.route,
        Routes.Setup.route,
        Routes.Permissions.route,
        Routes.DriveSetup.route,
    )
}
