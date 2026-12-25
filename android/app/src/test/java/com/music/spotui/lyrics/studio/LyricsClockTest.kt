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
package com.music.spotui.lyrics.studio

import androidx.compose.runtime.RememberObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsClockTest {
    @Test
    fun aValueFollowsThePositionAndIsPublishedOnlyWhenItChanges() {
        val clock = LyricsClock(0L)
        var asked = 0
        val second = clock.follow { asked++; it / 1000L }
        (second as RememberObserver).onRemembered()
        asked = 0

        assertFalse("Nothing moved", clock.moveTo(900L))
        assertEquals(0L, second.longValue)
        assertTrue("The second moved", clock.moveTo(1_000L))
        assertEquals(1L, second.longValue)
        assertEquals("The rule runs once per move", 2, asked)
        assertFalse(clock.moveTo(1_000L))
        assertEquals("A clock that stands still asks nothing", 2, asked)
    }

    @Test
    fun aValueStartsAtThePositionOfTheClock() {
        val clock = LyricsClock(4_200L)
        val second = clock.follow { it / 1000L }
        assertEquals(4L, second.longValue)
        // The position may move between the first composition and the moment it is applied.
        clock.moveTo(6_100L)
        (second as RememberObserver).onRemembered()
        assertEquals(6L, second.longValue)
    }

    @Test
    fun aForgottenValueNoLongerFollows() {
        val clock = LyricsClock(0L)
        val second = clock.follow { it / 1000L }
        (second as RememberObserver).onRemembered()
        second.onForgotten()
        clock.moveTo(5_000L)
        assertEquals(0L, second.longValue)
    }

    @Test
    fun aLineIsDrawnAtOneFixedTimeBeforeAndAfterItMoves() {
        val line = StudioLine(
            10_000L,
            "one two",
            listOf(StudioWord(10_000L, 10_500L, "one "), StudioWord(10_500L, 11_000L, "two")),
            sungUntilMs = 11_000L,
        )
        assertEquals(line.drawnTime(0L), line.drawnTime(line.animatesFromMs - 1L))
        assertEquals(line.drawnTime(line.animatesUntilMs + 1L), line.drawnTime(600_000L))
        for (moving in listOf(line.animatesFromMs, 10_400L, line.animatesUntilMs)) {
            assertEquals(moving, line.drawnTime(moving))
        }
    }

    @Test
    fun theSeekLineMovesInStepsOfHalfAPixel() {
        // Three minutes on a line of 450 pixels: 180,000 ms / 900 half pixels = 200 ms.
        assertEquals(12_200L, seekLinePosition(12_245L, 180_000L, 450))
        assertEquals(12_200L, seekLinePosition(12_399L, 180_000L, 450))
        assertEquals(12_400L, seekLinePosition(12_400L, 180_000L, 450))
        assertEquals("Without a known length every position is shown", 12_345L, seekLinePosition(12_345L, 0L, 450))
        assertEquals("A line that is not laid out yet does not divide by zero", 0L, seekLinePosition(12_345L, 180_000L, 0))
    }
}
