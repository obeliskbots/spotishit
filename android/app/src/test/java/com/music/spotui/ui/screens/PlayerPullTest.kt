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

package com.music.spotui.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks when Now Playing closes after it was pulled down. */
class PlayerPullTest {
    private fun closes(offset: Float, velocity: Float) = PlayerPull.closes(offset, velocity, height = 2000, minVelocity = 300f)

    @Test
    fun aQuickDragClosesAfterAShortWay() {
        assertTrue(closes(offset = 30f, velocity = 900f))
    }

    @Test
    fun aSlowDragClosesOnlyAfterAFifthOfThePage() {
        assertFalse(closes(offset = 390f, velocity = 0f))
        assertTrue(closes(offset = 410f, velocity = 0f))
    }

    @Test
    fun aPagePushedBackUpStaysOpen() {
        assertFalse(closes(offset = 1500f, velocity = -900f))
    }
}
