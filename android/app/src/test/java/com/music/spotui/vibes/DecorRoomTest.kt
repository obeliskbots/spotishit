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

package com.music.spotui.vibes

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The room above the top row of Now Playing, in a window without a status bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class DecorRoomTest {
    private val app = RuntimeEnvironment.getApplication()

    @After
    fun reset() = Vibes.save(app, VibeSettings())

    @Test
    fun aChainOfLightsStaysClearOfTheTopRow() {
        val lights = Bitmap.createBitmap(411, 80, Bitmap.Config.ARGB_8888)
        VibeDecor(1f).draw(Canvas(lights), Decor.LIGHTS, 411f, 0f, 1.7f, -1, -1)
        val row = IntArray(411)
        val lowest = (0 until 80).last { y ->
            lights.getPixels(row, 0, 411, 0, y, 411, 1)
            row.any { it ushr 24 > 60 }
        }
        val room = room(VibeSettings(decor = Decor.LIGHTS))
        assertTrue("the row starts at $room, the lights end at $lowest", room > lowest)
    }

    @Test
    fun withoutADecorationThereThePageKeepsItsLayout() {
        assertEquals(0f, room(VibeSettings(decor = Decor.NONE)))
        assertEquals(0f, room(VibeSettings(decor = Decor.LIGHTS, where = Where.TABS)))
    }

    private fun room(settings: VibeSettings): Float {
        Vibes.save(app, settings)
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var room = -1f
        controller.get().setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) { room = roomUnderDecor().value }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        controller.pause().stop().destroy()
        return room
    }
}
