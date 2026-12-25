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

import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.unit.Density
import com.music.spotui.ui.components.FlingSettle
import com.music.spotui.ui.components.SettledFlingBehavior
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/** Checks that a flick on the app in the Customize editor moves it, as drawn, as far as at full size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StageFlingTest {
    private class FrameClock : MonotonicFrameClock {
        var frames = 0
        private var time = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            frames++
            time += 8_333_333L
            return onFrame(time)
        }
    }

    private val density = 3f
    private val standard = SettledFlingBehavior(splineBasedDecay(Density(density)), FlingSettle.SETTLE_DP * density)

    /** Distance in the list's own pixels, and the number of frames. */
    private fun fling(behavior: FlingBehavior, velocity: Float): Pair<Float, Int> {
        val clock = FrameClock()
        var travelled = 0f
        val scope = object : ScrollScope {
            override fun scrollBy(pixels: Float): Float = pixels.also { travelled += it }
        }
        runBlocking(clock) { with(behavior) { scope.performFling(velocity) } }
        return travelled to clock.frames
    }

    @Test
    fun aFlickGoesAsFarAsAtFullSize() {
        for (finger in listOf(1_200f, 5_000f, -9_000f)) for (scale in listOf(0.42f, 0.7f)) {
            val (full, fullFrames) = fling(standard, finger)
            // The list is drawn smaller, so the same finger speed reaches it enlarged.
            val (list, frames) = fling(StageFlingBehavior(standard, density) { scale }, finger / scale)
            assertEquals("$finger at $scale", full, list * scale, abs(full) * 0.01f + 1f)
            assertTrue("time at $finger and $scale: $frames, $fullFrames", abs(frames - fullFrames) <= 1)
            val (before, _) = fling(standard, finger / scale)
            assertTrue("without the adapted curve it went further", abs(before * scale) > abs(full) * 1.25f)
        }
    }

    @Test
    fun atFullSizeTheListKeepsItsOwnFling() {
        for (finger in listOf(1_200f, -9_000f)) {
            assertEquals(fling(standard, finger), fling(StageFlingBehavior(standard, density) { 1f }, finger))
        }
    }
}
