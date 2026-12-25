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
package com.music.spotui.ui.bedtime

import com.music.spotui.bedtime.BedtimePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a finger on the dial means. */
class BedtimeDialTest {
    private val night = BedtimePlan(from = 23 * 60, to = 7 * 60)

    @Test
    fun aTurnOfTheDialIsADay() {
        assertEquals(0, minuteAt(0f))
        assertEquals(6 * 60, minuteAt(90f))
        assertEquals(12 * 60, minuteAt(180f))
        // Five minutes are the smallest step, and the last one before midnight leads back to it.
        assertEquals(5, minuteAt(1f))
        assertEquals(0, minuteAt(359.8f))
    }

    @Test
    fun theNearestEndIsTakenFirst() {
        assertEquals(Grip.START, gripAt(night, 22 * 60 + 40, reach = 45))
        assertEquals(Grip.START, gripAt(night, 23 * 60 + 30, reach = 45))
        assertEquals(Grip.END, gripAt(night, 7 * 60 + 30, reach = 45))
        assertEquals(Grip.NIGHT, gripAt(night, 3 * 60, reach = 45))
        assertNull(gripAt(night, 12 * 60, reach = 45))
        val short = BedtimePlan(from = 60, to = 120)
        assertEquals(Grip.START, gripAt(short, 80, reach = 45))
        assertEquals(Grip.END, gripAt(short, 100, reach = 45))
    }
}
