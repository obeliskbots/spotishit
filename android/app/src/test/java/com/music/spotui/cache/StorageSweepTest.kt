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
package com.music.spotui.cache

import android.app.Application
import com.music.spotui.cache.StorageBudget.Group
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Checks that a sweep shortly after a full measure takes only the managed song folders anew, and
 * that a full measure is made when it is asked for or when the limit falls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageSweepTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val mb = CacheSettings.MB
    private val limit = 4 * CacheSettings.GB
    private val settings = File(app.filesDir, "sweep-test-settings.bin")

    @After
    fun tearDown() {
        settings.delete()
    }

    @Test
    fun aSweepSoonAfterAFullMeasureReusesTheOtherFolders() {
        settings.writeBytes(ByteArray(1000))
        val first = StorageBudget.enforce(app, limit, managedSongBytes = 10 * mb, full = true)
        val appData = first[Group.APP_DATA]

        settings.writeBytes(ByteArray(5000))
        val second = StorageBudget.enforce(app, limit, managedSongBytes = 12 * mb)

        assertEquals("the other folders keep their measured size", appData, second[Group.APP_DATA])
        assertEquals("the song folders are taken anew", first[Group.SONGS] + 2 * mb, second[Group.SONGS])
        assertEquals(second, StorageBudget.last)

        val full = StorageBudget.enforce(app, limit, managedSongBytes = 12 * mb, full = true)
        assertEquals(appData + 4000, full[Group.APP_DATA])
    }

    @Test
    fun aLowerLimitMeasuresEverythingAgain() {
        settings.writeBytes(ByteArray(1000))
        val first = StorageBudget.enforce(app, limit, managedSongBytes = 0L, full = true)

        settings.writeBytes(ByteArray(3000))
        val lower = StorageBudget.enforce(app, limit / 2, managedSongBytes = 0L)

        assertEquals(first[Group.APP_DATA] + 2000, lower[Group.APP_DATA])
    }
}
