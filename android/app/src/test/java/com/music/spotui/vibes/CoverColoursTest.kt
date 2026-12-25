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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.music.spotui.stream.ThemeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The colour the Library takes from a cover. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverColoursTest {
    private val black = 0xFF000000.toInt()

    /** A 48 pixel cover in [ground] with a square of [side] pixels in [mark]. */
    private fun cover(ground: Int, mark: Int = ground, side: Float = 0f): Bitmap =
        Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(ground)
                drawRect(4f, 4f, 4f + side, 4f + side, Paint().apply { color = mark })
            }
        }

    @Test
    fun aSmallStrongColourOnBlackIsFound() {
        val red = 0xFFE03040.toInt()
        assertEquals(ThemeStore.hsv(red)[0], ThemeStore.hsv(strongestColour(cover(black, red, 14f)))[0], 6f)
    }

    @Test
    fun theColourThatCoversMoreWins() {
        val yellow = 0xFFF2DC20.toInt()
        val purple = 0xFF7A30D0.toInt()
        assertEquals(ThemeStore.hsv(yellow)[0], ThemeStore.hsv(strongestColour(cover(yellow, purple, 16f)))[0], 6f)
    }

    @Test
    fun aGreyCoverStaysGrey() {
        val hsv = ThemeStore.hsv(strongestColour(cover(0xFF909090.toInt(), 0xFF303030.toInt(), 20f)))
        assertTrue("saturation ${hsv[1]}", hsv[1] < 0.05f)
    }

    @Test
    fun textStaysReadableOnEveryHue() {
        val dark = 0xFF101014.toInt()
        val light = 0xFFF4F1EA.toInt()
        for (hue in 0 until 360 step 15) {
            val colour = android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), 1f, 1f))
            val deep = Color(behindText(colour, dark)).luminance()
            val pale = Color(behindText(colour, light)).luminance()
            assertTrue("white on hue $hue: ${1.05f / (deep + 0.05f)}", 1.05f / (deep + 0.05f) >= 4.4f)
            assertTrue("dark text on hue $hue: ${(pale + 0.05f) / 0.055f}", (pale + 0.05f) / 0.055f >= 7f)
        }
    }
}
