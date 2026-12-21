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
package com.music.spotui.power

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAwakeTest {
    private val idle = ScreenAwake.IDLE_LIMIT_MS

    @Test
    fun chargingKeepsTheScreenOnAsChosen() {
        assertTrue(ScreenAwake.allowed(limitIdle = true, charging = true, saving = true, sinceTouchMs = idle * 4))
    }

    @Test
    fun savingReleasesTheScreenAtOnce() {
        assertFalse(ScreenAwake.allowed(limitIdle = false, charging = false, saving = true, sinceTouchMs = 0))
    }

    @Test
    fun aLongTimeWithoutATouchReleasesTheScreen() {
        assertTrue(ScreenAwake.allowed(limitIdle = true, charging = false, saving = false, sinceTouchMs = idle - 1))
        assertFalse(ScreenAwake.allowed(limitIdle = true, charging = false, saving = false, sinceTouchMs = idle))
        assertTrue(ScreenAwake.allowed(limitIdle = false, charging = false, saving = false, sinceTouchMs = idle * 2))
    }
}
