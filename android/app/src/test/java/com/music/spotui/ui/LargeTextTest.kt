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

package com.music.spotui.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.components.miniTextFit
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.headingScrolls
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Parts with a height of their own at the text sizes that Android offers. One dp is one pixel here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class LargeTextTest {
    @Test
    fun aButtonGrowsWithALabelOfTwoLines() {
        assertEquals(listOf(58, 54), buttons(1f))
        val (red, outlined) = buttons(2f)
        assertTrue("$red", red > 2 * 2 * 16)
        assertTrue("$outlined", outlined > 2 * 2 * 15)
    }

    @Test
    fun theMiniPlayerShowsBothLinesWhole() {
        for (height in listOf(56f, 60f, 62f)) {
            assertEquals(1f, miniTextFit(height, 1f))
            assertEquals(1f, miniTextFit(height, 1.3f))
            assertTrue(34f * 2f * miniTextFit(height, 2f) <= height)
        }
    }

    @Test
    fun aHeadingScrollsOnlyWhereTheRowsNeedItsRoom() {
        assertFalse(value(1f) { headingScrolls(592.dp) })
        assertFalse(value(1.3f) { headingScrolls(840.dp) })
        assertTrue(value(2f) { headingScrolls(592.dp) })
        assertTrue(value(1f) { headingScrolls(400.dp) })
    }

    /** The heights of the red and the outlined button in a page that is 272 dp wide. */
    private fun buttons(fontScale: Float): List<Int> {
        val heights = IntArray(2)
        show(fontScale) {
            Column(Modifier.width(272.dp)) {
                GlowButton("Continue in English (US)", {}, Modifier.onSizeChanged { heights[0] = it.height })
                GhostButton("Continue in Português (Brasil)", {}, Modifier.onSizeChanged { heights[1] = it.height })
            }
        }
        return heights.toList()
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
