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

import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** During which audio modes of the phone a restart by the app waits. */
class PhoneCallTest {
    @Test
    fun aRingingPhoneAndACallHoldEveryRestart() {
        for (lostSound in listOf(false, true)) {
            assertTrue(PhoneCall.holds(AudioManager.MODE_RINGTONE, lostSound))
            assertTrue(PhoneCall.holds(AudioManager.MODE_IN_CALL, lostSound))
            assertFalse(PhoneCall.holds(AudioManager.MODE_NORMAL, lostSound))
        }
    }

    @Test
    fun anInternetCallHoldsOnlyWhatLostItsSoundToIt() {
        assertTrue(PhoneCall.holds(AudioManager.MODE_IN_COMMUNICATION, lostSound = true))
        assertFalse(PhoneCall.holds(AudioManager.MODE_IN_COMMUNICATION, lostSound = false))
    }
}
