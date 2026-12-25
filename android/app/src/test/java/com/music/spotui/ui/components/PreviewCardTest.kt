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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviewCardTest {
    @Test
    fun runningSegmentsJoinFromOneHalfTurnToTheNext() {
        assertEquals(0f, PreviewCardMotion.head(0f), 0.001f)
        assertEquals(1f, PreviewCardMotion.head(1f), 0.001f)
        assertEquals(PreviewCardMotion.tail(0f) + 1f, PreviewCardMotion.tail(1f), 0.001f)
        for (i in 0..100) assertTrue(PreviewCardMotion.head(i / 100f) > PreviewCardMotion.tail(i / 100f))
    }

    @Test
    fun borderClosesCompletely() {
        assertEquals(0f, PreviewCardMotion.closing(0f), 0.001f)
        assertEquals(1f, PreviewCardMotion.closing(1f), 0.001f)
    }

    @Test
    fun coversOfDifferentColoursGiveDifferentBordersOfOneBrightness() {
        val covers = listOf(Color(0xFF7A1010), Color(0xFF0B3D91), Color(0xFF2E7D32), Color(0xFFFFEB3B))
        val borders = covers.map(PreviewCardMotion::border)
        assertEquals(covers.size, borders.toSet().size)
        for (border in borders) assertTrue("$border", abs(border.luminance() - 0.6f) < 0.05f)
        // A grey cover stays grey.
        val grey = PreviewCardMotion.border(Color(0xFF555555))
        assertTrue(maxOf(grey.red, grey.green, grey.blue) - minOf(grey.red, grey.green, grey.blue) < 0.06f)
    }
}
