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

package com.music.spotui.lyrics

import android.app.Application
import android.view.View
import androidx.core.view.children
import androidx.core.view.isVisible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Which backdrops lie on a surface below the window, and when. The shader needs the graphics of Android 15 in tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpicyBackdropTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun surfaceOf(backdrop: SpicyBackdrop) = backdrop.children.filterIsInstance<BackdropSurface>().singleOrNull()

    @Test
    fun nowPlayingUsesItsSurfaceOnlyWhileThePageIsAlone() {
        val backdrop = SpicyBackdrop(context)
        val surface = surfaceOf(backdrop)!!
        assertFalse(surface.isVisible)
        backdrop.alone(true)
        assertTrue(surface.isVisible)
        // A video next to the backdrop, or a page that moves away.
        backdrop.alone(false)
        assertFalse(surface.isVisible)
    }

    @Test
    fun aPictureOfTheSurfaceIsMadeWhenThatOfTheFrameBeforeIsTaken() {
        fun wait(deadlineMs: Long, periodMs: Long) =
            BackdropSurface.Step.waitMs(deadlineMs * 1_000_000L, periodMs * 1_000_000L, 1_000L * 1_000_000L)
        assertEquals("the window's frame is due in 20 ms, the one before in 9", 11L, wait(1_020L, 11L))
        assertEquals("nothing is shown before the window's frame", 0L, wait(1_008L, 11L))
        assertEquals("a system that names no time", 0L, wait(0L, 0L))
        assertEquals("a time too far away", 0L, wait(2_000L, 11L))
    }

    @Test
    fun theLyricsPageHasItsSurfaceAsTheFirstView() {
        val backdrop = SpicyBackdrop(context, true, true)
        assertEquals(View.VISIBLE, surfaceOf(backdrop)!!.visibility)
        assertEquals(0, backdrop.indexOfChild(surfaceOf(backdrop)))
    }

    @Test
    fun theLyricsCardAndTheWebPageDrawTheirBackdropThemselves() {
        assertEquals(null, surfaceOf(SpicyBackdrop(context, true, false)))
        assertEquals(null, surfaceOf(SpicyBackdrop(context, false, true)))
    }
}
