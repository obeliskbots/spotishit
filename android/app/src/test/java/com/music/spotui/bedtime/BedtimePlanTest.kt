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
package com.music.spotui.bedtime

import java.time.Duration
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hours of the night and when its work begins. */
class BedtimePlanTest {
    private val night = BedtimePlan(on = true, from = 23 * 60, to = 7 * 60)
    private fun at(hour: Int, minute: Int = 0) = LocalTime.of(hour, minute)
    private fun hours(count: Long) = Duration.ofHours(count)

    @Test
    fun aNightGoesOverMidnight() {
        assertEquals(8 * 60, night.length)
        assertTrue(night.holds(at(23)))
        assertTrue(night.holds(at(0)))
        assertTrue(night.holds(at(6, 59)))
        assertFalse(night.holds(at(7)))
        assertFalse(night.holds(at(22, 59)))
    }

    @Test
    fun aNightMayLieWithinOneDay() {
        val nap = night.copy(from = 9 * 60, to = 15 * 60)
        assertTrue(nap.holds(at(12)))
        assertFalse(nap.holds(at(8, 59)))
        assertFalse(nap.holds(at(23)))
    }

    @Test
    fun theTimeLeftIsNeverNothing() {
        assertEquals(hours(3), night.untilStart(at(20)))
        assertEquals(hours(24), night.untilStart(at(23)))
        assertEquals(hours(22), night.untilStart(at(1)))
        assertEquals(hours(8), night.untilEnd(at(23)))
        assertEquals(hours(1), night.untilEnd(at(6)))
    }

    @Test
    fun aNightLastsAnHourAtLeast() {
        val earlier = night.endingAt(23 * 60 + 20)
        assertEquals(23 * 60 + 20, earlier.to)
        assertEquals(22 * 60 + 20, earlier.from)
        val later = night.startingAt(6 * 60 + 30)
        assertEquals(6 * 60 + 30, later.from)
        assertEquals(7 * 60 + 30, later.to)
        assertEquals(night.copy(to = 9 * 60), night.endingAt(9 * 60))
        assertEquals(5, night.startingAt(BedtimePlan.DAY + 5).from)
    }

    @Test
    fun workBeginsWithTheNight() {
        assertEquals(hours(2), BedtimeJobs.untilNight(night, at(21)))
        assertEquals(Duration.ZERO, BedtimeJobs.untilNight(night, at(2)))
    }

    @Test
    fun whatIsLeftIsTriedAgainInTheSameNight() {
        assertEquals(Duration.ofMinutes(30), BedtimeJobs.wait(night, at(1), unfinished = true))
        assertEquals(hours(22), BedtimeJobs.wait(night, at(1), unfinished = false))
        // Half an hour later the night would be over.
        assertEquals(Duration.ofMinutes(16 * 60 + 20), BedtimeJobs.wait(night, at(6, 40), unfinished = true))
        assertEquals(hours(13), BedtimeJobs.wait(night, at(10), unfinished = true))
    }

    /** Spotify that plays elsewhere all night cost several minutes of work every half hour. */
    @Test
    fun playsThatWaitForSpotifyAreTriedLessAndLessOften() {
        var now = at(23)
        var tries = 0
        val waits = ArrayList<Long>()
        while (true) {
            val wait = BedtimeJobs.wait(night, now, unfinished = true, tries = ++tries)
            if (wait > hours(2)) break
            waits += wait.toMinutes()
            now = now.plus(wait)
        }
        assertEquals("the last try comes shortly before the end", listOf(30L, 60L, 120L, 120L, 120L), waits)
        assertEquals("songs do not wait longer", Duration.ofMinutes(30), BedtimeJobs.wait(night, at(1), unfinished = true, tries = 0))
        assertEquals(Duration.ofMinutes(90), BedtimeJobs.wait(night, at(5), unfinished = true, tries = 9))
    }
}
