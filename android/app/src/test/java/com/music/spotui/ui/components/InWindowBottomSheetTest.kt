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

package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host tests for [SheetMotion], the position rules of [InWindowBottomSheet]. The thresholds stand
 * for Material's 56 dp and 125 dp/s at a density of 1.
 */
class InWindowBottomSheetTest {

    private fun openSheet(): SheetMotion = SheetMotion().apply {
        thresholdPx = 56f
        velocityThresholdPx = 125f
        updateAnchors(hidden = 2000f, expanded = 200f)
        offset = 200f
        shown = true
    }

    @Test
    fun firstLayoutPlacesTheSheetBelowTheScreen() {
        val motion = SheetMotion()
        motion.updateAnchors(hidden = 2000f, expanded = 200f)
        assertEquals(2000f, motion.offset, 0f)
        assertFalse(motion.target(0f))
    }

    @Test
    fun dragsStayBetweenTheRestingPlaces() {
        val motion = openSheet()
        assertEquals(0f, motion.dispatch(-50f), 0f)
        assertEquals(300f, motion.dispatch(300f), 0f)
        assertEquals(500f, motion.offset, 0f)
        assertEquals(1500f, motion.dispatch(5000f), 0f)
        assertEquals(2000f, motion.offset, 0f)
    }

    @Test
    fun shortSlowDragReturnsOpen() {
        val motion = openSheet()
        motion.dispatch(55f)
        assertTrue(motion.target(0f))
        assertTrue(motion.target(124f))
    }

    @Test
    fun dragPastThresholdCloses() {
        val motion = openSheet()
        motion.dispatch(57f)
        assertFalse(motion.target(0f))
    }

    @Test
    fun fastDownwardFlingCloses() {
        val motion = openSheet()
        motion.dispatch(10f)
        assertFalse(motion.target(125f))
    }

    @Test
    fun openSheetDraggedFarDownClosesWhateverTheFlingDirection() {
        // Material 1.3.2 decides from the place the sheet last rested on: an open sheet moved more
        // than 56 dp down closes on release, whichever way it is flung.
        val motion = openSheet()
        motion.dispatch(600f)
        assertFalse(motion.target(-125f))
        assertFalse(motion.target(0f))
    }

    @Test
    fun closedSheetMovedUpOpensOnAFlingOrPastTheThreshold() {
        val motion = SheetMotion().apply {
            thresholdPx = 56f
            velocityThresholdPx = 125f
            updateAnchors(hidden = 2000f, expanded = 200f)
        }
        motion.dispatch(-30f)
        assertFalse(motion.target(0f))
        assertTrue(motion.target(-125f))
        motion.dispatch(-100f)
        assertTrue(motion.target(0f))
    }

    @Test
    fun idleSheetFollowsNewRestingPlaces() {
        val motion = openSheet()
        motion.updateAnchors(hidden = 1200f, expanded = 120f)
        assertEquals(120f, motion.offset, 0f)
    }

    @Test
    fun finishingListFlingDoesNotReopenAClosingSheet() {
        // A list fling that ends while the sheet slides away after Back or a scrim tap would
        // otherwise settle the sheet open again when it is still within 56 dp of the top.
        val motion = openSheet()
        motion.dispatch(20f)
        motion.animationTarget = false
        assertTrue(motion.closing)
        assertNull(motion.flingTarget(0f))
        assertNull(motion.flingTarget(-4000f))
    }

    @Test
    fun listFlingFollowsTheReleaseRuleWhenNotClosing() {
        val motion = openSheet()
        motion.dispatch(20f)
        assertFalse(motion.closing)
        assertEquals(motion.target(0f), motion.flingTarget(0f))
        assertEquals(motion.target(4000f), motion.flingTarget(4000f))
        motion.animationTarget = true
        assertFalse(motion.closing)
        assertEquals(motion.target(0f), motion.flingTarget(0f))
    }

    @Test
    fun predictiveBackShrinksByAtMostTheMaximumDistance() {
        // Material scales a sheet by up to 48 dp across its width and 24 dp down its height.
        assertEquals(1f, predictiveBackScale(0f, 48f, 1080f), 0f)
        assertEquals(1f - 48f / 1080f, predictiveBackScale(1f, 48f, 1080f), 1e-6f)
        assertEquals(1f - 24f / 1080f, predictiveBackScale(0.5f, 48f, 1080f), 1e-6f)
        // A sheet smaller than the distance shrinks by its own length at most.
        assertEquals(0f, predictiveBackScale(1f, 48f, 20f), 1e-6f)
        assertEquals(1f, predictiveBackScale(1f, 48f, 0f), 0f)
    }

    @Test
    fun onlyTheLastOpenedSheetIsOnTop() {
        val cover = SheetCover()
        assertFalse(cover.open)
        val lower = SheetToken()
        val upper = SheetToken()
        cover.stack.add(lower)
        assertTrue(cover.isTop(lower))
        cover.stack.add(upper)
        assertTrue(cover.open)
        assertFalse(cover.isTop(lower))
        assertTrue(cover.isTop(upper))
        cover.stack.remove(upper)
        assertTrue(cover.isTop(lower))
        cover.stack.remove(lower)
        assertFalse(cover.open)
    }

    /** A sheet that opened to its low place, as the sheet of the save buttons does. */
    private fun lowSheet(): SheetMotion = SheetMotion().apply {
        thresholdPx = 56f
        velocityThresholdPx = 125f
        updateAnchors(hidden = 2000f, expanded = 200f, partial = 1300f)
        shown = true
        offset = openAt
    }

    @Test
    fun aLowSheetRisesReturnsAndCloses() {
        val motion = lowSheet()
        assertEquals(1300f, motion.offset, 0f)
        assertEquals(0f, motion.raisedFraction(), 0f)
        assertEquals(SheetPlace.PARTIAL, motion.place(0f))
        assertEquals(SheetPlace.EXPANDED, motion.place(-125f))
        assertEquals(SheetPlace.HIDDEN, motion.place(125f))
        motion.dispatch(-57f)
        assertEquals(SheetPlace.EXPANDED, motion.place(0f))
        motion.dispatch(114f)
        assertEquals(SheetPlace.HIDDEN, motion.place(0f))
    }

    @Test
    fun aRaisedSheetGoesBackToItsLowPlaceFirst() {
        val motion = lowSheet()
        motion.raised = true
        motion.offset = motion.openAt
        assertEquals(1f, motion.raisedFraction(), 0f)
        motion.dispatch(300f)
        assertEquals(SheetPlace.PARTIAL, motion.place(125f))
        assertEquals(SheetPlace.PARTIAL, motion.place(0f))
        motion.dispatch(1000f)
        assertEquals(SheetPlace.HIDDEN, motion.place(125f))
    }

    @Test
    fun aBarAtTheFootFollowsTheSheetBetweenItsPlaces() {
        val motion = lowSheet()
        assertEquals(1300f - 200f, motion.lowered(), 0f)
        motion.dispatch(-300f)
        assertEquals(800f, motion.lowered(), 0f)
        // Below its low place the sheet slides away with everything in it.
        motion.dispatch(900f)
        assertEquals(1300f - 200f, motion.lowered(), 0f)
        motion.offset = motion.expandedAt
        assertEquals(0f, motion.lowered(), 0f)
        assertEquals(0f, openSheet().lowered(), 0f)
    }

    @Test
    fun thePageBeneathStaysDimmedWhileASheetIsOpen() {
        val low = lowSheet()
        assertTrue(low.dims)
        low.raised = true
        low.offset = low.openAt
        assertTrue(low.dims)
        assertTrue(openSheet().dims)
        low.animationTarget = false
        assertFalse(low.dims)
    }

    private fun noticeTop(sheetTop: Float): Int =
        sheetNoticeTop(sheetTop, height = 60, gap = 16, ceiling = 80, floor = 1700)

    @Test
    fun aNoticeSitsAboveTheSheetAndMovesWithIt() {
        assertEquals(800 - 16 - 60, noticeTop(800f))
        assertEquals(500 - 16 - 60, noticeTop(500f))
    }

    @Test
    fun aNoticeUsesTheRoomLeftUnderTheStatusBar() {
        // 20 pixels remain beside the notice, half of them beneath it.
        assertEquals(90, noticeTop(160f))
        assertEquals(80, noticeTop(140f))
    }

    @Test
    fun aNoticeWithoutRoomAboveTheSheetSitsWhereAPageShowsIt() {
        val onPage = 1700 - 16 - 60
        assertEquals(onPage, noticeTop(100f))
        assertEquals(onPage, noticeTop(Float.NaN))
        // A sheet that has slid away leaves the notice above the bars.
        assertEquals(onPage, noticeTop(2000f))
    }
}
