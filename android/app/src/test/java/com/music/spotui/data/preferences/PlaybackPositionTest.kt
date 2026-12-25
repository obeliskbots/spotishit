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
package com.music.spotui.data.preferences

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The position of the stored session, which lies in a file of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackPositionTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val session: SharedPreferences = context.getSharedPreferences("PlaybackState", Context.MODE_PRIVATE)

    private fun read() = PlaybackPosition.read(context, session)

    @Test
    fun theLastPositionIsRead() {
        PlaybackPosition.save(context, 3_600_000L)
        PlaybackPosition.save(context, 9L)
        assertEquals(9L, read())
        PlaybackPosition.save(context, 0L)
        assertEquals("0 is no position", 9L, read())
    }

    @Test
    fun aNewSessionDoesNotTakeThePositionOfTheOneBefore() {
        PlaybackPosition.save(context, 42_000L)
        session.edit().also(PlaybackPosition::reset).commit()
        assertEquals(0L, read())
        PlaybackPosition.save(context, 7_000L)
        assertEquals(7_000L, read())
    }

    @Test
    fun thePositionOfAnOlderVersionCounts() {
        session.edit().putString("positionEpoch", "a").putLong("positionMs", 1L).commit()
        context.getSharedPreferences("PlaybackPosition", Context.MODE_PRIVATE).edit()
            .putString("positionEpoch", "a").putLong("positionMs", 65_000L).commit()
        assertEquals(65_000L, read())
        PlaybackPosition.save(context, 70_000L)
        assertEquals(70_000L, read())
    }
}
