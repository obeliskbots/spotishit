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

import org.junit.Assert.assertTrue
import org.junit.Test

/** The frames of an animation lie on the shared steps and still come as often as it asks for. */
class FramePaceTest {
    /** Ten seconds of frames, each drawn [late] milliseconds after its step. */
    private fun frames(periodMs: Long, late: Long = 4L): List<Long> {
        val pace = FramePace()
        val steps = mutableListOf<Long>()
        var now = 1_000_000L
        while (now < 1_010_000L) {
            val step = now + pace.untilNext(now, periodMs)
            steps += step
            now = step + late
        }
        return steps
    }

    @Test
    fun everyFrameLiesOnAStep() {
        for (period in listOf(33L, 50L, 80L)) assertTrue(frames(period).all { it % FRAME_STEP_MS == 0L })
    }

    @Test
    fun framesComeAsOftenAsAskedFor() {
        assertAbout(200, frames(50L))
        assertAbout(303, frames(33L))
        assertAbout(125, frames(80L))
    }

    @Test
    fun aFrameThatIsLateLosesNoFurtherFrames() = assertAbout(200, frames(50L, late = 18L))

    @Test
    fun framesMissedDuringARestAreNotMadeUpFor() {
        val pace = FramePace()
        pace.untilNext(1_000_000L, 50L)
        val steps = generateSequence(1_005_000L) { it + pace.untilNext(it, 50L) }.take(5).toList()
        assertTrue(steps.zipWithNext().drop(1).all { (a, b) -> b - a in 33L..66L })
    }

    private fun assertAbout(expected: Int, frames: List<Long>) =
        assertTrue("${frames.size} frames, not about $expected", frames.size in expected - 2..expected + 2)
}
