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
package com.music.spotui.ui.components

import android.app.Application
import android.content.Context
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** One switch turns every vibration of the app off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HapticsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** Counts what is asked of Android. */
    private class Touched(context: Context) : View(context) {
        var played = 0

        override fun performHapticFeedback(constant: Int): Boolean {
            played++
            return true
        }
    }

    @Test
    fun vibrationsPlayUntilTheyAreSwitchedOff() {
        val view = Touched(context)
        val vibrator = shadowOf(context.getSystemService(Vibrator::class.java))
        assertTrue(Haptics.on(context))
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        Haptics.follow(view)
        assertEquals(1, view.played)
        assertTrue(view.isHapticFeedbackEnabled)

        Haptics.turn(context, false)
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        Haptics.follow(view)
        Haptics.buzz(context)
        assertEquals(1, view.played)
        assertFalse(view.isHapticFeedbackEnabled)
        assertFalse(vibrator.isVibrating)

        Haptics.turn(context, true)
        Haptics.buzz(context)
        assertTrue(vibrator.isVibrating)
    }

    /** The search field stayed as it was until the page was opened again. */
    @Test
    fun aPageThatIsOpenFollowsTheSwitch() {
        val field = Touched(context)
        Haptics.follow(field)
        Haptics.turn(context, false)
        assertFalse(field.isHapticFeedbackEnabled)
        Haptics.turn(context, true)
        assertTrue(field.isHapticFeedbackEnabled)
    }

    @Test
    fun noOtherSourceVibratesByItself() {
        val own = File("src/main/java").walk()
            .filter { it.extension == "kt" || it.extension == "java" }
            .filter { file -> file.readText().let { ".performHapticFeedback(" in it && "LocalHapticFeedback" !in it || "VibrationEffect" in it } }
            .map { it.name }
            .toList()
        assertEquals(listOf("Haptics.kt"), own)
    }
}
