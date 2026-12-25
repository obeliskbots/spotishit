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

package com.music.spotui.ui.screens

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The height of a song in the queue at the text sizes that Android offers. One dp is one pixel here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QueueRowHeightTest {
    @Test
    fun aSongInTheQueueHasRoomForBothLines() {
        assertEquals(64f, value(1f) { queueRowHeight().value })
        for (scale in listOf(1.3f, 1.5f, 2f)) {
            val height = value(scale) { queueRowHeight().value }
            val lines = value(scale) { with(LocalDensity.current) { 20.sp.toPx() + 18.sp.toPx() } }
            assertTrue("$height at $scale", height >= lines + 3f)
        }
    }

    private fun <T> value(fontScale: Float, read: @Composable () -> T): T {
        var value: T? = null
        show(fontScale) { value = read() }
        return value!!
    }

    private fun show(fontScale: Float, content: @Composable () -> Unit) {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale), content = content)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        controller.pause().stop().destroy()
    }
}
