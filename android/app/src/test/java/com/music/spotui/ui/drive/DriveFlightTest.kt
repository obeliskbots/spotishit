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
package com.music.spotui.ui.drive

import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The movement on the Google Drive page: where the ball, the mark and the things between them are. */
class DriveFlightTest {
    private val stage = DriveStage(x = 195f, ballY = 372f, driveY = 122f, unit = 1f)
    private val flight = DriveFlight(stage, things = 6)

    @Test
    fun theStrandsLeadFromTheBallToTheMark() {
        for (k in 0..2) {
            assertEquals(stage.ballY - 34f, flight.strand(k, 0f, 3f).y, 0.01f)
            assertEquals(stage.driveY + 26f, flight.strand(k, 1f, 3f).y, 0.01f)
            assertEquals(stage.x, flight.strand(k, 1f, 3f).x, 0.01f)
        }
    }

    @Test
    fun nothingLeavesTheBallBeforeTheMarkIsThere() {
        assertNull(flight.place(0, DriveFlight.READY - 0.01f))
        assertEquals(-1f, DriveFlight.landed(DriveFlight.READY), 0f)
        assertEquals(0f, DriveFlight.beat(DriveFlight.READY), 0f)
    }

    @Test
    fun everyThingEndsInTheMark() {
        for (i in 0 until 6) {
            val arrives = DriveFlight.READY + i * DriveFlight.EVERY + DriveFlight.FLIGHT
            val last = flight.place(i, arrives - 0.001f)!!
            assertEquals(stage.x, last.spot.x, 1f)
            assertEquals(stage.driveY, last.spot.y, 1f)
            assertTrue(last.alpha < 0.05f)
            assertNull(flight.place(i, arrives + 0.05f))
            assertNotNull(flight.place(i, arrives + 0.5f))
            assertEquals(i, DriveFlight.arrival(arrives, 6))
        }
    }

    @Test
    fun aThingNeverJumps() {
        val step = 1f / 60f
        for (i in 0 until 6) {
            var before = flight.place(i, DriveFlight.READY + 1f)
            var t = DriveFlight.READY + 1f
            while (t < DriveFlight.READY + 20f) {
                t += step
                val now = flight.place(i, t)
                val then = before
                if (now != null && then != null) {
                    // Half of its own size is the most that a thing moves from one picture to the next.
                    assertTrue("thing $i at $t", abs(now.spot.x - then.spot.x) < 31f && abs(now.spot.y - then.spot.y) < 31f)
                }
                before = now
            }
        }
    }

    @Test
    fun thePictureFitsIntoEveryArea() {
        for (area in listOf(Rect(0f, 0f, 390f, 540f), Rect(0f, 0f, 320f, 300f), Rect(0f, 40f, 420f, 400f), Rect(0f, 0f, 1600f, 1900f))) {
            val stage = stageIn(area, 1f)
            val mark = DriveMark.HEIGHT * 1.42f / 2f * stage.unit
            assertTrue("$area", stage.driveY - mark >= area.top && stage.ballY + 118f * stage.unit <= area.bottom + 1f)
            assertTrue("$area", stage.unit * 390f <= area.width + 1f)
            assertEquals(area.center.x, stage.x, 0.01f)
        }
    }
}
