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

package com.music.spotui.stream

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks what counts as a refusal of this device and when Direct counts as in use. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectDeviceVerdictTest {

    @Test
    fun licenseRefusalsCountButRateLimitsDoNot() {
        assertTrue(DirectDeviceVerdict.isDeviceRefusal("Firefox fallback: license rejected: HTTP 403"))
        assertTrue(DirectDeviceVerdict.isDeviceRefusal("track=x phase=Firefox fallback: license rejected: HTTP 403 stage=license-and-player-prepare"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("license rejected: HTTP 429"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("Direct standby HTTP 403"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("too many requests"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal(null))
    }

    @Test
    fun aStartCountsAsUseForThreeDays() {
        val context = RuntimeEnvironment.getApplication()
        assertFalse(DirectDeviceVerdict.usedLately(context))
        DirectDeviceVerdict.noteSuccess(context)
        assertTrue(DirectDeviceVerdict.usedLately(context))
        val prefs = context.getSharedPreferences("spotishit_direct_device", 0)
        prefs.edit().putLong("started_at", System.currentTimeMillis() - DirectDeviceVerdict.USED_LATELY_MS - 1_000L).commit()
        assertFalse(DirectDeviceVerdict.usedLately(context))
    }

    @Test
    fun theFirstRefusalCountsAsDeclinedUntilDirectStartsASong() {
        val context = RuntimeEnvironment.getApplication()
        var changes = 0
        DirectDeviceVerdict.onChange = { changes++ }
        try {
            assertFalse(DirectDeviceVerdict.declined(context))
            DirectDeviceVerdict.noteRefusal(context, "track-1", "license rejected: HTTP 429")
            assertFalse(DirectDeviceVerdict.declined(context))
            DirectDeviceVerdict.noteRefusal(context, "track-1", "license rejected: HTTP 403")
            assertTrue(DirectDeviceVerdict.declined(context))
            assertFalse("one track is not a verdict on the device", DirectDeviceVerdict.unavailable(context))
            assertEquals(1, changes)
            DirectDeviceVerdict.noteSuccess(context)
            assertFalse(DirectDeviceVerdict.declined(context))
            assertEquals(2, changes)
        } finally {
            DirectDeviceVerdict.onChange = null
        }
    }
}
