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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Checks how a cover fills the rounded rectangle of a tilted cover: centred, cropped and with its own pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TiltedCoverTest {
    /** A cover that is red on its left half and blue on its right half. */
    private fun cover(width: Int, height: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        for (x in 0 until width) for (y in 0 until height) setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
    }

    private fun filled(source: Bitmap, size: Int): Bitmap {
        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = coverShader(source, size.toFloat(), size.toFloat()) }
        Canvas(result).drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        return result
    }

    @Test
    fun aCoverOfTheSameSizeKeepsItsPixels() {
        val source = cover(96, 96)
        val result = filled(source, 96)
        for (x in 0 until 96) assertEquals("pixel $x", source.getPixel(x, 40), result.getPixel(x, 40))
    }

    @Test
    fun aWideCoverIsCroppedToItsMiddle() {
        val result = filled(cover(300, 100), 50)
        assertEquals(Color.RED, result.getPixel(0, 25))
        assertEquals(Color.RED, result.getPixel(23, 25))
        assertEquals(Color.BLUE, result.getPixel(26, 25))
        assertEquals(Color.BLUE, result.getPixel(49, 25))
    }

    @Test
    fun aHighCoverFillsTheWholeBox() {
        val result = filled(cover(40, 90), 60)
        for ((x, y) in listOf(0 to 0, 0 to 59)) assertEquals("$x,$y", Color.RED, result.getPixel(x, y))
        for ((x, y) in listOf(59 to 0, 59 to 59)) assertEquals("$x,$y", Color.BLUE, result.getPixel(x, y))
    }
}
