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
import org.junit.Test

class ScrollingTextTest {
    @Test
    fun aLineMovesToTheLeftUntilItsSecondCopyStandsWhereItBegan() {
        // A place of 300 pixels leaves a third of it between the line and its copy.
        assertEquals(0 to 600, scrolledPlaces(0f, 500, 300, rtl = false))
        assertEquals(-150 to 450, scrolledPlaces(150.2f, 500, 300, rtl = false))
        assertEquals(-600 to 0, scrolledPlaces(600f, 500, 300, rtl = false))
    }

    @Test
    fun aTextReadFromTheRightBeginsAtTheRightEdgeAndMovesToTheRight() {
        // The right edge of the line, and later of its copy, is at the right edge of the place.
        assertEquals(-200 to -800, scrolledPlaces(0f, 500, 300, rtl = true))
        assertEquals(400 to -200, scrolledPlaces(600f, 500, 300, rtl = true))
    }
}
