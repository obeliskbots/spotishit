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

package com.music.spotui.lyrics

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lyrics and pictures saved while the clock of the device was ahead: such a time counts as long ago. */
class ClockSetBackTest {
    private fun checkedAt(time: Long, checked: Boolean = false) = JSONObject().put("mode", "Line").put("source", "LRCLIB")
        .put("timingCheck", JSONObject().put("version", LyricsTimingCheck.VERSION).put("at", time).put("checked", checked))

    @Test
    fun theTimingOfLyricsIsCheckedAgainAfterADay() {
        assertFalse(LyricsTimingCheck.due(checkedAt(NOW - DAY / 2), NOW))
        assertTrue(LyricsTimingCheck.due(checkedAt(NOW - DAY - 1), NOW))
        assertTrue("noted a year ahead", LyricsTimingCheck.due(checkedAt(NOW + 365 * DAY), NOW))
        assertFalse("a finished check is not repeated", LyricsTimingCheck.due(checkedAt(NOW + 365 * DAY, checked = true), NOW))
    }

    @Test
    fun aPictureIsLoadedAgainAfterThirtyDays() {
        assertTrue(SpicyAvatars.isFresh(NOW, NOW))
        assertTrue(SpicyAvatars.isFresh(NOW - 29 * DAY, NOW))
        assertFalse(SpicyAvatars.isFresh(NOW - 30 * DAY, NOW))
        assertFalse("saved a year ahead", SpicyAvatars.isFresh(NOW + 365 * DAY, NOW))
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val NOW = 1_780_000_000_000L
    }
}
