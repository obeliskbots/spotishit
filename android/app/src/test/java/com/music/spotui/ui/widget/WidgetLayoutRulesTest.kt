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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain JVM checks for the widget size rules: layouts, buttons, rows and the For you plan. */
class WidgetLayoutRulesTest {

    @Test
    fun playerLayoutFollowsHeightThenWidth() {
        assertEquals(WidgetLayout.STRIP, WidgetLayoutRules.layout(WidgetKind.PLAYER, 320, 72))
        assertEquals(WidgetLayout.STRIP, WidgetLayoutRules.layout(WidgetKind.PLAYER, 120, 60))
        assertEquals(WidgetLayout.CARD, WidgetLayoutRules.layout(WidgetKind.PLAYER, 320, 180))
        assertEquals(WidgetLayout.FULL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 320, 330))
        assertEquals(WidgetLayout.COVER_SMALL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 150, 217))
    }

    @Test
    fun oneUiCellSizesGetTheirOwnLayouts() {
        // One UI reports about 98 dp per row plus 119 dp for each further row, and the widget is
        // laid out at that size before the home screen scales it.
        assertEquals(WidgetLayout.STRIP, WidgetLayoutRules.layout(WidgetKind.PLAYER, 406, 98))
        assertEquals(WidgetLayout.STRIP, WidgetLayoutRules.layout(WidgetKind.PLAYER, 320, 98))
        assertEquals(WidgetLayout.CARD, WidgetLayoutRules.layout(WidgetKind.PLAYER, 406, 217))
        assertEquals(WidgetLayout.CARD, WidgetLayoutRules.layout(WidgetKind.PLAYER, 235, 217))
        assertEquals(WidgetLayout.COVER_SMALL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 150, 217))
        assertEquals(WidgetLayout.FULL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 406, 336))
        assertEquals(WidgetLayout.FULL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 320, 574))
    }

    @Test
    fun theDjTalkTakesTheWholeWidget() {
        assertEquals(null, WidgetLayoutRules.talk(406, 98))
        assertEquals(WidgetLayout.DJ, WidgetLayoutRules.talk(406, 217))
        assertEquals(WidgetLayout.DJ_TALL, WidgetLayoutRules.talk(406, 336))
        assertEquals(WidgetLayout.DJ_TALL, WidgetLayoutRules.talk(150, 217))
    }

    @Test
    fun coverAndForYouLayouts() {
        assertEquals(WidgetLayout.COVER_SMALL, WidgetLayoutRules.layout(WidgetKind.COVER, 150, 150))
        assertEquals(WidgetLayout.COVER_SMALL, WidgetLayoutRules.layout(WidgetKind.COVER, 300, 120))
        assertEquals(WidgetLayout.COVER, WidgetLayoutRules.layout(WidgetKind.COVER, 140, 316))
        assertEquals(WidgetLayout.COVER, WidgetLayoutRules.layout(WidgetKind.PLAYER, 140, 316))
        assertEquals(WidgetLayout.COVER_SMALL, WidgetLayoutRules.layout(WidgetKind.PLAYER, 110, 316))
        assertEquals(WidgetLayout.COVER, WidgetLayoutRules.layout(WidgetKind.COVER, 260, 260))
        assertEquals(WidgetLayout.STRIP, WidgetLayoutRules.layout(WidgetKind.FOR_YOU, 320, 80))
        assertEquals(WidgetLayout.FOR_YOU, WidgetLayoutRules.layout(WidgetKind.FOR_YOU, 320, 230))
    }

    @Test
    fun stripDropsButtonsFromTheLeastImportantAsItNarrows() {
        val wide = WidgetLayoutRules.stripButtons(420, likeWanted = true, appWanted = true)
        assertEquals(StripButtons(like = true, previous = true, next = true, app = true), wide)
        // One UI's four-column row keeps both skip buttons.
        val four = WidgetLayoutRules.stripButtons(320, likeWanted = true, appWanted = true)
        assertTrue(four.next)
        assertTrue(four.previous)
        assertFalse(four.app)
        val narrow = WidgetLayoutRules.stripButtons(235, likeWanted = true, appWanted = true)
        assertEquals(StripButtons(like = false, previous = false, next = false, app = false), narrow)
    }

    @Test
    fun stripTextKeepsItsMinimumWidth() {
        for (width in 150..600 step 10) {
            val buttons = WidgetLayoutRules.stripButtons(width, likeWanted = true, appWanted = true)
            assertTrue("text too narrow at $width", WidgetLayoutRules.stripText(width, 98, buttons) >= minOf(90, width - 142))
        }
    }

    @Test
    fun stripRespectsHiddenButtons() {
        val buttons = WidgetLayoutRules.stripButtons(400, likeWanted = false, appWanted = false)
        assertFalse(buttons.like)
        assertFalse(buttons.app)
        assertTrue(buttons.next)
    }

    @Test
    fun cardUsesItsHeightForTheCoverAndKeepsTheTitleReadable() {
        // Five columns by two rows: a large cover, shuffle and repeat and the DJ ring all fit.
        assertEquals(ControlsPlan(art = true, modes = true, dj = true), WidgetLayoutRules.card(406, 217, true, true))
        assertEquals(162, WidgetLayoutRules.cardArt(406, 217))
        // A narrow card gives up the artwork before the text gets too narrow.
        assertFalse(WidgetLayoutRules.card(235, 217, true, true).art)
        assertEquals(ControlsPlan(art = true, modes = false, dj = false), WidgetLayoutRules.card(406, 217, false, false))
    }

    @Test
    fun fullPlayerUsesTheWholeWidthForItsButtons() {
        assertEquals(ControlsPlan(art = true, modes = true, dj = true), WidgetLayoutRules.full(340, true, true))
        assertEquals(ControlsPlan(art = true, modes = false, dj = true), WidgetLayoutRules.full(220, true, true))
        assertEquals(ControlsPlan(art = true, modes = false, dj = true), WidgetLayoutRules.full(240, false, true))
    }

    @Test
    fun listRowsOnlyAppearOnceTheLyricsHaveRoom() {
        assertEquals(0, WidgetLayoutRules.listRows(200))
        assertEquals(0, WidgetLayoutRules.listRows(336))
        assertTrue(WidgetLayoutRules.listRows(455) >= 1)
        assertEquals(WidgetLayoutRules.MAX_LIST_ROWS, WidgetLayoutRules.listRows(2000))
        var previous = 0
        for (height in 180..800 step 10) {
            val rows = WidgetLayoutRules.listRows(height)
            assertTrue("rows shrank at $height", rows >= previous)
            previous = rows
        }
    }

    @Test
    fun coversPerRowStaysBetweenThreeAndTheLayoutLimit() {
        assertEquals(3, WidgetLayoutRules.coversPerRow(120))
        assertEquals(WidgetLayoutRules.MAX_COVERS, WidgetLayoutRules.coversPerRow(2000))
        for (width in 150..900 step 25) {
            val size = WidgetLayoutRules.coverSize(width)
            val count = WidgetLayoutRules.coversPerRow(width)
            assertTrue("covers overflow at $width", count * (size + 6) <= width - 24 + 6 || size == 48)
        }
    }

    @Test
    fun forYouPlanFillsTheHeightInOrder() {
        val small = WidgetLayoutRules.forYou(320, 120, hasTrack = true, pills = 6, coverSections = 2)
        assertFalse(small.header)
        val medium = WidgetLayoutRules.forYou(320, 230, hasTrack = true, pills = 6, coverSections = 2)
        assertTrue(medium.header)
        assertTrue(medium.nowPlaying)
        assertTrue(medium.pillRows >= 1)
        val large = WidgetLayoutRules.forYou(320, 520, hasTrack = false, pills = 6, coverSections = 2)
        assertFalse(large.nowPlaying)
        assertEquals(3, large.pillRows)
        assertTrue(large.coverRows >= 1)
        val nothing = WidgetLayoutRules.forYou(320, 400, hasTrack = false, pills = 0, coverSections = 0)
        assertEquals(0, nothing.pillRows)
        assertEquals(0, nothing.coverRows)
    }

    @Test
    fun forYouPlanNeverUsesMoreThanItsHeight() {
        for (height in 96..700 step 7) {
            val plan = WidgetLayoutRules.forYou(320, height, hasTrack = true, pills = 6, coverSections = 2)
            var used = 24
            if (plan.header) used += 36
            if (plan.nowPlaying) used += 66
            if (plan.pillRows > 0) used += 20 + plan.pillRows * 52
            used += plan.coverRows * (10 + 21 + WidgetLayoutRules.coverSize(320) + 4 + 16)
            assertTrue("plan at $height uses $used", used <= height)
        }
    }

    @Test
    fun currentSizeUsesThePortraitOrLandscapeEnds() {
        assertEquals(300 to 180, WidgetLayoutRules.currentSize(300, 380, 120, 180, true, 1, 1))
        assertEquals(380 to 120, WidgetLayoutRules.currentSize(300, 380, 120, 180, false, 1, 1))
        assertEquals(250 to 72, WidgetLayoutRules.currentSize(0, 0, 0, 0, true, 250, 72))
        assertEquals(380 to 120, WidgetLayoutRules.currentSize(0, 380, 120, 0, true, 1, 1))
    }

    /** At text size 2.0 the lower half of the times was cut off by their row of 16 dp. */
    @Test
    fun timesStayInTheirRowWithLargeText() {
        for (fontScale in listOf(0.85f, 1f, 1.14f, 1.3f)) assertEquals(10f, WidgetLayoutRules.timeSp(fontScale), 0f)
        for (fontScale in listOf(1.5f, 2f, 2.28f)) assertEquals(13.5f, WidgetLayoutRules.timeSp(fontScale) * fontScale, 0.01f)
    }

    @Test
    fun timeAndProgress() {
        assertEquals("0:00", WidgetLayoutRules.time(-5))
        assertEquals("3:07", WidgetLayoutRules.time(187_400))
        assertEquals("1:02:03", WidgetLayoutRules.time(3_723_000))
        assertEquals(0, WidgetLayoutRules.progress(1000, 0))
        assertEquals(500, WidgetLayoutRules.progress(60_000, 120_000))
        assertEquals(1000, WidgetLayoutRules.progress(200_000, 120_000))
    }

    @Test
    fun greetingMatchesHomeAndChangesAtItsBoundaries() {
        assertEquals("Good night", WidgetLayoutRules.greeting(3))
        assertEquals("Good morning", WidgetLayoutRules.greeting(5))
        assertEquals("Good afternoon", WidgetLayoutRules.greeting(12))
        assertEquals("Good evening", WidgetLayoutRules.greeting(21))
        assertEquals("Good night", WidgetLayoutRules.greeting(22))
    }
}
