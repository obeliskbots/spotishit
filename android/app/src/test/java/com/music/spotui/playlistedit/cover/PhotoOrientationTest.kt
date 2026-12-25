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

package com.music.spotui.playlistedit.cover

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks that the eight ways a camera can store a photo are all turned upright. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhotoOrientationTest {

    /** Where the first pixel to the right and the first one below lie after turning, as directions. */
    private fun turned(orientation: Int): List<Int> {
        val points = floatArrayOf(1f, 0f, 0f, 1f)
        PhotoOrientation.upright(orientation).mapVectors(points)
        return points.map { Math.round(it) }
    }

    /**
     * The Exif standard names for each value which side of the picture the first row and the first
     * column of the stored pixels are: 6 is "right, top", so what lies to the right goes down.
     */
    @Test
    fun theFirstRowAndColumnComeToTheSidesExifNames() {
        val right = listOf(1, 0)
        val left = listOf(-1, 0)
        val down = listOf(0, 1)
        val up = listOf(0, -1)
        assertEquals("1: top, left", right + down, turned(1))
        assertEquals("2: top, right", left + down, turned(2))
        assertEquals("3: bottom, right", left + up, turned(3))
        assertEquals("4: bottom, left", right + up, turned(4))
        assertEquals("5: left, top", down + right, turned(5))
        assertEquals("6: right, top", down + left, turned(6))
        assertEquals("7: right, bottom", up + left, turned(7))
        assertEquals("8: left, bottom", up + right, turned(8))
        assertEquals("a value that is not known", right + down, turned(0))
    }
}
