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

package com.music.spotui.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which losses of the connection make the open page load again. */
class ConnectionLossesTest {
    private val losses = ConnectionLosses()

    private fun see(offline: Boolean, blocked: Boolean = false, onScreen: Boolean = true, shown: Boolean = false) =
        losses.update(offline, blocked, onScreen, shown)

    @Test
    fun aConnectionHeldBackWhileTheAppIsClosedIsNotLost() {
        repeat(3) {
            see(offline = true, blocked = true, onScreen = false)
            assertFalse(losses.lost)
            // The app is opened a moment before Android gives the connection back.
            see(offline = true, blocked = true, onScreen = true)
            assertFalse(losses.lost)
            see(offline = false)
        }
        assertEquals(0, losses.returns)
    }

    @Test
    fun aConnectionThatStaysAwayIsLostOnceTheListenerIsTold() {
        see(offline = true, blocked = true, onScreen = false)
        see(offline = true, blocked = true, onScreen = true, shown = true)
        assertTrue(losses.lost)
        see(offline = false, shown = true)
        assertFalse(losses.lost)
        assertEquals(1, losses.returns)
    }

    @Test
    fun aRealLossCountsOnScreenAndBehindIt() {
        see(offline = true)
        assertTrue(losses.lost)
        see(offline = false)
        see(offline = true, onScreen = false)
        assertTrue(losses.lost)
        see(offline = false, onScreen = false)
        assertEquals(2, losses.returns)
    }
}
