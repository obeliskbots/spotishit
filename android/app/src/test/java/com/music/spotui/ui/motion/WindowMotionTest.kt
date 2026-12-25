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

package com.music.spotui.ui.motion

import android.app.Application
import android.provider.Settings
import com.music.spotui.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The windows of the app are quick on every phone, also on one set to shorter animations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WindowMotionTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun aPhoneAtFullLengthGetsTheShorterMotion() {
        windowsAt(1f)
        assertEquals(R.style.QuickZoomMotion, WindowMotion.zoom(app))
    }

    @Test
    fun aPhoneAtHalfLengthKeepsItsMotion() {
        windowsAt(0.5f)
        assertEquals(android.R.style.Animation_Dialog, WindowMotion.zoom(app))
    }

    private fun windowsAt(scale: Float) {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, scale)
    }
}
