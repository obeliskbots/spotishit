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

package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Test

/** The clock of a song's start leaves out the time in which the process stood still. */
class RunningClockTest {

    @Test
    fun timeInWhichTheProcessStoodStillIsLeftOut() {
        var time = 1_000L
        val clock = RunningClock { time }
        repeat(4) {
            time += 250L
            clock.now()
        }
        assertEquals("a running loop reads the real time", 2_000L, clock.now())
        // The process stood still for eight minutes.
        time += 480_000L
        assertEquals(4_000L, clock.now())
        time += 250L
        assertEquals(4_250L, clock.now())
    }
}
