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

package com.music.spotui.play

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The drawn icons of Search. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SearchIconsTest {
    @Test
    fun backPointsTheOtherWayInALayoutFromRightToLeft() {
        val ltr = picture(SearchIcons.BACK, View.LAYOUT_DIRECTION_LTR)
        val rtl = picture(SearchIcons.BACK, View.LAYOUT_DIRECTION_RTL)
        assertTrue(different(ltr, rtl, mirrored = false) > 0)
        assertEquals(0, different(ltr, rtl, mirrored = true))
        assertEquals(0, different(picture(SearchIcons.SEARCH, View.LAYOUT_DIRECTION_LTR), picture(SearchIcons.SEARCH, View.LAYOUT_DIRECTION_RTL), mirrored = false))
    }

    private fun picture(kind: Int, direction: Int): Bitmap {
        val icon = SearchIcons(kind, Color.WHITE)
        icon.setLayoutDirection(direction)
        icon.setBounds(0, 0, SIDE, SIDE)
        return Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).also { icon.draw(Canvas(it)) }
    }

    private fun different(a: Bitmap, b: Bitmap, mirrored: Boolean): Int = (0 until SIDE * SIDE).count { i ->
        val x = i % SIDE
        val y = i / SIDE
        abs(Color.alpha(a.getPixel(x, y)) - Color.alpha(b.getPixel(if (mirrored) SIDE - 1 - x else x, y))) > 64
    }

    private companion object {
        const val SIDE = 48
    }
}
