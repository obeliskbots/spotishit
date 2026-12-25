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
package com.music.spotui.ui.window

import android.app.Dialog
import android.view.View
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import com.music.spotui.NavigationButtons
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.HostedSheet
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.theme.SpotuiTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Android's three navigation buttons are dark over what is light and white over what is dark. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = android.app.Application::class)
class NavigationButtonsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val Window.darkButtons get() = WindowCompat.getInsetsController(this, decorView).isAppearanceLightNavigationBars

    @Before
    fun light() {
        ThemeStore.apply(context, "Paper", "F6F7F9 FFFFFF EDEFF3 E2E6EC 15181C 5A626C 1F7A4D C4CAD3 D3304A 444B55")
    }

    @After
    fun usual() {
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
    }

    @Test
    fun theMainWindowFollowsThePageAndTheSheetOnTop() {
        val sheets = SheetCover()
        var tabs by mutableStateOf(true)
        val host = WindowHost(400, 800) { SpotuiTheme { NavigationButtons(overTabs = tabs, sheets) } }
        val window = host.activity.window
        assertEquals("over the tabs", true, window.darkButtons)

        tabs = false
        host.settle()
        assertEquals("on Now Playing", false, window.darkButtons)

        val sheet = HostedSheet(1, aboveSearch = false).apply { containerColor = Color.White }
        sheets.hosted.add(sheet)
        host.settle()
        assertEquals("over a light sheet on Now Playing", true, window.darkButtons)

        sheet.containerColor = Color(0xFF1C1C1E)
        tabs = true
        host.settle()
        assertEquals("over a dark sheet", false, window.darkButtons)

        sheets.hosted.clear()
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
        host.settle()
        assertEquals("with the usual dark theme", false, window.darkButtons)
    }

    @Test
    fun aPageInItsOwnWindowFollowsItsColour() {
        WindowHost(400, 800) {
            androidx.compose.ui.window.Dialog({}, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                EdgeToEdgeWindow(resize = false)
            }
        }
        assertEquals(true, ShadowDialog.getLatestDialog().window!!.darkButtons)
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test
    fun materialsSheetFollowsItsColour() {
        for ((colour, dark) in listOf(Color.White to true, Color(0xFF1C1C1E) to false)) {
            WindowHost(400, 800) { AppModalBottomSheet({}, containerColor = colour) { } }
            assertEquals("$colour", dark, ShadowDialog.getLatestDialog().window!!.darkButtons)
        }
    }

    @Test
    fun aSheetOfViewsFollowsItsColour() {
        val host = WindowHost(400, 800) { }
        val window = Dialog(host.activity).window!!
        window.reachBottomEdge(View(host.activity), 0xffffffff.toInt())
        assertEquals(true, window.darkButtons)
        window.reachBottomEdge(View(host.activity), 0xff202b2f.toInt())
        assertEquals(false, window.darkButtons)
    }
}
