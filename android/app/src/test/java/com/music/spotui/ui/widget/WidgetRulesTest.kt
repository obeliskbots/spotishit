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

package com.music.spotui.ui.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain JVM checks for the widget colour, contrast, shortcut and tile rules. */
class WidgetRulesTest {

    @Test
    fun ambiencePrefersDarkVibrantThenMuted() {
        assertEquals(1 to 2, WidgetRules.ambience(1, 2))
        assertEquals(2 to 2, WidgetRules.ambience(null, 2))
        assertEquals(1 to 1, WidgetRules.ambience(1, null))
        assertEquals(WidgetRules.DEFAULT_TOP to WidgetRules.DEFAULT_BOTTOM, WidgetRules.ambience(null, null))
    }

    @Test
    fun foregroundIsBlackOnLightTintsAndWhiteOnDarkTints() {
        assertEquals(WidgetRules.WHITE, WidgetRules.foreground(WidgetRules.BLACK, WidgetRules.BLACK))
        assertEquals(WidgetRules.BLACK, WidgetRules.foreground(WidgetRules.WHITE, WidgetRules.WHITE))
        val lightTint = 0xfff4e3c1.toInt()
        assertEquals(WidgetRules.BLACK, WidgetRules.foreground(lightTint, 0xffe8c9a0.toInt()))
        val darkTint = 0xff1d2b53.toInt()
        assertEquals(WidgetRules.WHITE, WidgetRules.foreground(darkTint, 0xff7e2553.toInt()))
    }

    @Test
    fun chosenForegroundMeetsContrastOnBothTintEnds() {
        val pairs = listOf(
            0xff1d2b53.toInt() to 0xff7e2553.toInt(),
            0xfff4e3c1.toInt() to 0xffe8c9a0.toInt(),
            0xff606060.toInt() to 0xff404040.toInt(),
        )
        for ((top, bottom) in pairs) {
            val foreground = WidgetRules.foreground(top, bottom)
            assertTrue(WidgetRules.contrast(top, foreground) >= 4.5)
            assertTrue(WidgetRules.contrast(bottom, foreground) >= 4.5)
        }
    }

    @Test
    fun contrastRangesFromOneToTwentyOne() {
        assertEquals(21.0, WidgetRules.contrast(WidgetRules.BLACK, WidgetRules.WHITE), 0.001)
        assertEquals(1.0, WidgetRules.contrast(WidgetRules.WHITE, WidgetRules.WHITE), 0.001)
    }

    @Test
    fun withAlphaReplacesOnlyTheAlphaChannel() {
        assertEquals(0x80112233.toInt(), WidgetRules.withAlpha(0xff112233.toInt(), 0x80))
    }

    @Test
    fun cornerRadiusFollowsLookScaleAndIsCapped() {
        assertEquals(14f, WidgetRules.cornerRadius(70f, 1f), 0.001f)
        assertEquals(21f, WidgetRules.cornerRadius(100f, 1.05f), 0.001f)
        // The scale is clamped to 2.4, so 70 * 0.2 * 2.4 = 33.6 is below the half-size cap of 35.
        assertEquals(33.6f, WidgetRules.cornerRadius(70f, 10f), 0.001f)
        assertEquals(WidgetRules.cornerRadius(70f, 0.3f), WidgetRules.cornerRadius(70f, 0f), 0.001f)
        assertEquals(48f, WidgetRules.cornerRadius(100f, 40f), 0.001f)
    }

    @Test
    fun backgroundCornerIsAFixedTwentySixDpAtAnyWidgetSize() {
        // The result is in bitmap pixels; scaled back to the widget it is 26 dp at every size.
        // A 4x2 widget (250x132 dp, 312x165 px bitmap) and a 4x3 one (250x205 dp, 312x256 px).
        val small = WidgetRules.backgroundCornerPx(312, 165, 132)
        assertEquals(165f * WidgetRules.BACKGROUND_CORNER_DP / 132f, small, 0.001f)
        assertEquals(WidgetRules.BACKGROUND_CORNER_DP, small * 132f / 165f, 0.001f)
        val large = WidgetRules.backgroundCornerPx(312, 256, 205)
        assertEquals(WidgetRules.BACKGROUND_CORNER_DP, large * 205f / 256f, 0.001f)
        // A tall widget must not turn into a pill: the radius stays far below half the height.
        val tall = WidgetRules.backgroundCornerPx(312, 512, 410)
        assertEquals(WidgetRules.BACKGROUND_CORNER_DP, tall * 410f / 512f, 0.001f)
        // A very short bitmap is capped at half of its shorter side.
        assertEquals(5f, WidgetRules.backgroundCornerPx(40, 10, 20), 0.001f)
    }

    @Test
    fun tileCornersAreEightDpOfTheFortyFourDpCover() {
        assertEquals(8f / 44f, WidgetRules.tileCornerFraction(), 0.0001f)
        assertEquals(8f, WidgetRules.tileCornerFraction() * 44f, 0.001f)
    }

    @Test
    fun secondRowIsShownOnlyWhenThereAreTilesForIt() {
        val four = WidgetRules.tiles((1..3).map { WidgetShortcut("p$it", "playlist", "P$it", "") }, 8)
        assertTrue(four.size <= WidgetRules.TILES_PER_ROW)
        val eight = WidgetRules.tiles((1..7).map { WidgetShortcut("p$it", "playlist", "P$it", "") }, 8)
        assertTrue(eight.size > WidgetRules.TILES_PER_ROW)
    }

    @Test
    fun tileCountIsOneRowOrTwoByHeight() {
        assertEquals(4, WidgetRules.tileCount(132))
        assertEquals(4, WidgetRules.tileCount(179))
        assertEquals(8, WidgetRules.tileCount(180))
        assertEquals(8, WidgetRules.tileCount(206))
    }

    @Test
    fun pinnedRowsOpenFirstThenMostRecent() {
        val items = listOf(
            WidgetShortcut("p-old", "playlist", "Old", "", recent = 10),
            WidgetShortcut("a-new", "album", "New", "", recent = 50),
            WidgetShortcut("dj", "playlist", "DJ", "", recent = 1, pinned = true),
            WidgetShortcut("p-mid", "playlist", "Mid", "", recent = 30),
        )
        assertEquals(
            listOf("dj", "a-new", "p-mid", "p-old"),
            WidgetRules.sortedShortcuts(items).map { it.id },
        )
    }

    @Test
    fun sortedShortcutsDropLikedDownloadsAndDuplicates() {
        val items = listOf(
            WidgetShortcut("liked-songs", "playlist", "Liked", "", recent = 99),
            WidgetShortcut("downloaded-offline", "playlist", "Downloads", "", recent = 98),
            WidgetShortcut("p1", "playlist", "One", "", recent = 5),
            WidgetShortcut("p1", "playlist", "One", "", recent = 5),
            WidgetShortcut("p1", "album", "One", "", recent = 5),
        )
        val kept = WidgetRules.sortedShortcuts(items)
        assertEquals(listOf("playlist", "album"), kept.map { it.kind })
        assertEquals(listOf("p1", "p1"), kept.map { it.id })
    }

    @Test
    fun tilesStartWithLikedSongsAndStopAtCount() {
        val stored = (1..9).map { WidgetShortcut("p$it", "playlist", "P$it", "") }
        val four = WidgetRules.tiles(stored, 4)
        assertEquals(4, four.size)
        assertEquals(WidgetRules.LIKED_ID, four.first().id)
        assertEquals(listOf("p1", "p2", "p3"), four.drop(1).map { it.id })
        assertEquals(8, WidgetRules.tiles(stored, 8).size)
        assertEquals(1, WidgetRules.tiles(emptyList(), 8).size)
    }

    @Test
    fun pinnedRowsMatchTheLibrarysOwnList() {
        assertTrue(WidgetRules.isPinnedRow("liked-songs", "Liked Songs"))
        assertTrue(WidgetRules.isPinnedRow("x", "DJ"))
        assertTrue(WidgetRules.isPinnedRow("x", "Listening history"))
        assertTrue(!WidgetRules.isPinnedRow("abc", "Road trip"))
    }
}
