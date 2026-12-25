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

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.window.LocalPageWidth
import com.music.spotui.ui.window.WindowHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Now Playing beside the page, over the whole window and as a page of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NowPlayingPaneTest {
    private lateinit var nav: NavHostController
    private var size by mutableStateOf(1280 to 800)
    private var pageWidth = 0f

    /** How often the content of the pane was made anew. */
    private var made = 0

    @Before
    @After
    fun startClosed() {
        NowPlayingPane.close()
        if (NowPlayingPane.enlarged) NowPlayingPane.resize(RuntimeEnvironment.getApplication())
    }

    private fun app(width: Int, height: Int): WindowHost {
        size = width to height
        return WindowHost(width, height) {
            val (widthDp, heightDp) = size
            nav = rememberNavController()
            val window = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = widthDp
                screenHeightDp = heightDp
            }
            CompositionLocalProvider(LocalConfiguration provides window) {
                Box(Modifier.fillMaxSize(), Alignment.TopStart) {
                    Box(Modifier.requiredSize(widthDp.dp, heightDp.dp)) {
                        PaneBesidePage(
                            nav = nav,
                            windowWidth = widthDp.dp,
                            pane = {
                                LaunchedEffect(Unit) { made++ }
                                Box(Modifier.fillMaxSize().named("pane"))
                            },
                        ) {
                            pageWidth = LocalPageWidth.current.value
                            NavHost(nav, Routes.Home.route, Modifier.named("page")) {
                                composable(Routes.Home.route) { Box(Modifier.fillMaxSize()) }
                                composable(Routes.Liked.route) { Box(Modifier.fillMaxSize()) }
                                composable(Routes.Player.route) {
                                    if (NowPlayingPane.fits) LaunchedEffect(Unit) { NowPlayingPane.replacePage(nav) }
                                    Box(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun WindowHost.back() {
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }

    private val route get() = nav.currentDestination?.route

    @Test
    fun itOpensBesideThePage() {
        for ((width, height) in listOf(1280 to 800, 800 to 1280, 673 to 841, 841 to 673)) {
            startClosed()
            val host = app(width, height)
            assertEquals(width.toFloat(), host["page"].width, 1f)
            NowPlayingPane.show(nav)
            host.settle()
            assertTrue(NowPlayingPane.shown)
            assertEquals(Routes.Home.route, route)
            val pane = host["pane"]
            assertTrue("$width x $height", host["page"].right + 8f <= pane.left)
            assertEquals(width - 8f, pane.right, 1f)
            assertEquals(host["page"].width, pageWidth, 1f)
            assertTrue("$width x $height", pageWidth >= 336f)
        }
    }

    @Test
    fun itIsAPageWhereTheWindowHasNoRoom() {
        for ((width, height) in listOf(411 to 914, 360 to 800, 914 to 411, 600 to 960)) {
            val host = app(width, height)
            NowPlayingPane.show(nav)
            host.settle()
            assertFalse(NowPlayingPane.shown)
            assertEquals("$width x $height", Routes.Player.route, route)
            // A second call leaves the one page there is.
            NowPlayingPane.show(nav)
            host.settle()
            host.back()
            assertEquals("$width x $height", Routes.Home.route, route)
        }
    }

    @Test
    fun theEnlargedPaneFillsTheWindowAndIsTheSameOne() {
        val host = app(1280, 800)
        NowPlayingPane.show(nav)
        host.settle()
        NowPlayingPane.resize(host.activity)
        host.settle()
        assertEquals(1280f, host["pane"].width, 1f)
        assertEquals(800f, host["pane"].height, 1f)
        assertTrue(NowPlayingPane.fillsWindow)
        NowPlayingPane.resize(host.activity)
        host.settle()
        assertEquals(420f, host["pane"].width, 1f)
        assertEquals(1, made)
    }

    @Test
    fun itOpensInItsLastSize() {
        val host = app(1280, 800)
        NowPlayingPane.show(nav)
        NowPlayingPane.resize(host.activity)
        NowPlayingPane.close()
        host.settle()
        assertFalse(NowPlayingPane.shown)
        NowPlayingPane.show(nav)
        host.settle()
        assertTrue(NowPlayingPane.fillsWindow)
    }

    @Test
    fun backLeavesThePagesFirstAndThenClosesThePane() {
        val host = app(1280, 800)
        nav.navigate(Routes.Liked.route)
        host.settle()
        NowPlayingPane.show(nav)
        host.settle()
        host.back()
        assertEquals(Routes.Home.route, route)
        assertTrue(NowPlayingPane.shown)
        host.back()
        assertFalse(NowPlayingPane.shown)
        assertEquals(Routes.Home.route, route)
    }

    @Test
    fun backClosesTheEnlargedPaneOverThePageBeneath() {
        val host = app(1280, 800)
        nav.navigate(Routes.Liked.route)
        host.settle()
        NowPlayingPane.show(nav)
        NowPlayingPane.resize(host.activity)
        host.settle()
        host.back()
        assertFalse(NowPlayingPane.shown)
        assertEquals(Routes.Liked.route, route)
    }

    @Test
    fun aPageOpenedFromTheEnlargedPaneIsUncovered() {
        val host = app(1280, 800)
        NowPlayingPane.show(nav)
        NowPlayingPane.resize(host.activity)
        host.settle()
        nav.navigate(Routes.Liked.route)
        host.settle()
        assertTrue(NowPlayingPane.shown)
        assertFalse(NowPlayingPane.fillsWindow)
    }

    @Test
    fun itStaysOpenWhenTheWindowChanges() {
        val host = app(1280, 800)
        NowPlayingPane.show(nav)
        host.settle()
        size = 800 to 1280
        host.settle()
        assertTrue(NowPlayingPane.shown)
        assertEquals("turning the tablet keeps the same pane", 1, made)

        size = 411 to 800
        host.settle()
        assertFalse(NowPlayingPane.shown)
        assertEquals(Routes.Player.route, route)

        size = 1280 to 800
        host.settle()
        assertTrue(NowPlayingPane.shown)
        assertEquals(Routes.Home.route, route)
    }
}
