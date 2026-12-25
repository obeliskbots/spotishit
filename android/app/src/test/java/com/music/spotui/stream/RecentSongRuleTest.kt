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
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The rule that shuffle leaves out songs of the last days. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecentSongRuleTest {
    private val context = RuntimeEnvironment.getApplication()
    private val track = "1111111111111111111111"
    private val song = SongsModel(1, "Song", "", "Artist", "", "https://open.spotify.com/track/$track", track)

    private fun playedDaysAgo(days: Long) {
        Tune.history(context).edit().putLong(track, System.currentTimeMillis() - days * 86_400_000L).commit()
    }

    @Test
    fun onlySongsOfTheLastDaysAreLeftOut() {
        Tune.prefs(context).edit().putInt("recent_days", 7).commit()
        playedDaysAgo(2)
        assertEquals("recent", Tune.reject(context, song, true))
        playedDaysAgo(8)
        assertNull(Tune.reject(context, song, true))
    }

    @Test
    fun aSongPlayedWhileTheClockWasAheadPlaysAgain() {
        Tune.prefs(context).edit().putInt("recent_days", 7).commit()
        playedDaysAgo(-4 * 365)
        assertNull(Tune.reject(context, song, true))
    }
}
