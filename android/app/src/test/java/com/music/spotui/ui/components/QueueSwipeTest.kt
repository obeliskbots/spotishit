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
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the swipe that adds a song row to the queue. */
class QueueSwipeTest {
    private val slop = 21f

    @Test
    fun onlyAnAlmostStraightMoveToTheRightTakesTheRow() {
        assertEquals(QueueSwipe.Start.WAIT, QueueSwipe.decide(20f, 5f, slop))
        assertEquals(QueueSwipe.Start.ROW, QueueSwipe.decide(24f, 5f, slop))
        // 13 degrees counts, 20 degrees is a scroll.
        assertEquals(QueueSwipe.Start.ROW, QueueSwipe.decide(42f, 10f, slop))
        assertEquals(QueueSwipe.Start.LIST, QueueSwipe.decide(42f, 15f, slop))
        assertEquals(QueueSwipe.Start.LIST, QueueSwipe.decide(24f, -40f, slop))
        assertEquals(QueueSwipe.Start.LIST, QueueSwipe.decide(3f, 30f, slop))
        // To the left the row does nothing.
        assertEquals(QueueSwipe.Start.LIST, QueueSwipe.decide(-60f, 0f, slop))
    }

    @Test
    fun theRowStopsAtItsLimitAndCountsFromHalfOfIt() {
        val swipe = QueueSwipe()
        swipe.start(1080, 0f)
        assertFalse(swipe.move(200f))
        assertFalse(swipe.counts())
        assertTrue("the step over the point reports it once", swipe.move(60f))
        assertFalse(swipe.move(10f))
        assertTrue(swipe.counts())
        swipe.move(900f)
        assertEquals(486f, swipe.offset, 0.5f)
    }

    @Test
    fun movingBackBeforeLettingGoTakesItBack() {
        val swipe = QueueSwipe()
        swipe.start(1080, 0f)
        swipe.move(300f)
        assertTrue(swipe.counts())
        swipe.move(-200f)
        assertFalse(swipe.counts())
        assertTrue(swipe.move(180f))
    }
}
