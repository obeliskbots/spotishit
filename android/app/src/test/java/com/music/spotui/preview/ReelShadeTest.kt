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
package com.music.spotui.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests how far the backdrop of a preview card is darkened. */
class ReelShadeTest {
    @Test
    fun darkAndMiddleCoversKeepTheirColours() {
        assertEquals(0f, reelShade(0f), 0f)
        assertEquals(0f, reelShade(0.6f), 0f)
    }

    @Test
    fun aWhiteCoverIsDarkenedToTheLimit() {
        val left = 0.65f * (1f - reelShade(1f))
        assertEquals(0.44f, left, 0.001f)
        // White text on that grey has a contrast of at least 4.5 to 1.
        val linear = Math.pow(((left + 0.055) / 1.055), 2.4)
        assertTrue(1.05 / (linear + 0.05) >= 4.5)
    }
}
