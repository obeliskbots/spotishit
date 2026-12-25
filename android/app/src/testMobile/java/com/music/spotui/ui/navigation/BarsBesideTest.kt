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

package com.music.spotui.ui.navigation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.ui.window.PaneMax
import com.music.spotui.ui.window.WindowHost
import com.music.spotui.ui.window.windowLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The tab bar and the mini player of a wide window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BarsBesideTest {
    private val windows = listOf(800 to 1280, 1280 to 800, 673 to 841, 600 to 960)

    private fun use(look: Looks.Look) {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(Looks.save(context, look))
        LookUi.init(context)
    }

    private fun bars(width: Int, height: Int, withSong: Boolean) = WindowHost(width, height) {
        val song: @Composable (MiniFrame) -> Unit = { frame ->
            Box(
                Modifier.padding(start = frame.side.dp, end = frame.side.dp, bottom = frame.bottom.dp)
                    .fillMaxWidth().height(frame.height.dp).named("song"),
            )
        }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.align(Alignment.BottomCenter)) {
                BarsBeside(windowLayout(), song.takeIf { withSong }) { place -> Box(place.named("tabs")) }
            }
        }
    }

    @Test
    fun bothBarsStandBesideEachOtherInEveryLook() {
        for (preset in Looks.PRESETS.indices) {
            use(Looks.preset(preset))
            for ((width, height) in windows) {
                val at = "${Looks.PRESETS[preset]}, $width x $height"
                val host = bars(width, height, withSong = true)
                val tabs = host["tabs"]
                val song = host["song"]
                assertTrue(at, tabs.left >= 8f && tabs.right + 8f <= song.left && song.right <= width - 8f)
                assertTrue("$at: the tabs have ${tabs.width} dp", tabs.width >= 250f)
                assertTrue(at, song.width <= PaneMax.value)
                // Both stand on one line: the tab bar includes the gap below it.
                val below = if (LookUi.navDocked()) 4f else LookUi.navLift()
                assertEquals(at, tabs.bottom - below, song.bottom, 1f)
                assertTrue(at, song.top >= tabs.top - 1f)
            }
        }
    }

    @Test
    fun theTabBarStandsInTheMiddleWithoutASong() {
        use(Looks.preset(0))
        for ((width, height) in windows) {
            val tabs = bars(width, height, withSong = false)["tabs"]
            assertEquals(width / 2f, tabs.center.x, 1f)
            assertTrue(tabs.width <= 620f)
        }
    }
}
