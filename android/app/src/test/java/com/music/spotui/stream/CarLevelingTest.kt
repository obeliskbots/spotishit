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
import android.content.Context
import android.content.pm.PackageManager
import com.music.spotui.BuildConfig
import com.music.spotui.auto.CarDevice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Volume leveling before the listener chooses, on a phone and in a car. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarLevelingTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun used() = SoundConfig.of(context, EqualizerProfile())

    @After
    fun backToThePhoneBuild() {
        CarDevice.carBuild = BuildConfig.IS_CAR
    }

    @Test
    fun aCarLevelsEachSongUntilTheListenerChooses() {
        assertEquals("on a phone", 0, used().level)

        CarDevice.carBuild = true
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
        assertEquals("each song", 1, used().level)
        assertEquals("Normal", -14f, used().target)

        for (choice in listOf(0, 2)) {
            SoundFx.prefs(context).edit().putInt("level", choice).commit()
            assertEquals(choice, used().level)
        }
    }
}
