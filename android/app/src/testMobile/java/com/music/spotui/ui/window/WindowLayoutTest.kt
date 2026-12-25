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

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which windows are laid out for tablets. */
class WindowLayoutTest {
    private val phones = listOf(360 to 800, 411 to 914, 320 to 640, 914 to 411, 800 to 360)
    private val wide = listOf(800 to 1280, 1280 to 800, 673 to 841, 841 to 673, 600 to 960)

    @Test
    fun phonesTelevisionsAndHeadUnitsAreNotWide() {
        for ((width, height) in phones + listOf(960 to 540, 1024 to 480)) {
            val layout = WindowLayout(width, height)
            assertFalse("$width x $height", layout.wide)
            assertFalse("$width x $height", layout.hasPane)
        }
    }

    @Test
    fun tabletsAndUnfoldedPhonesAreWide() {
        for ((width, height) in wide) assertTrue("$width x $height", WindowLayout(width, height).wide)
    }

    @Test
    fun thePaneOpensOnlyWhereThePageKeepsAPhonesWidth() {
        assertFalse(WindowLayout(600, 960).hasPane)
        for ((width, height) in wide - (600 to 960)) {
            val layout = WindowLayout(width, height)
            assertTrue("$width x $height", layout.hasPane)
            assertTrue("$width x $height", width.dp - layout.paneWidth - PaneGap * 2 >= 336.dp)
        }
    }

    @Test
    fun onlyShortLandscapeWindowsHaveTheRail() {
        assertTrue(WindowLayout(914, 411).lowLandscape)
        assertFalse(WindowLayout(411, 914).lowLandscape)
        for ((width, height) in wide) assertFalse("$width x $height", WindowLayout(width, height).lowLandscape)
    }

    @Test
    fun thePaneIsNoWiderThanAPhone() {
        assertEquals(420.dp, WindowLayout(1280, 800).paneWidth)
        assertEquals(360.dp, WindowLayout(800, 1280).paneWidth)
    }
}
