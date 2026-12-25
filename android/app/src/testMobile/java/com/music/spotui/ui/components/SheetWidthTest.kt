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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.music.spotui.ui.window.WindowHost
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The width of a sheet, and what a cutout at the window's side does to its content. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SheetWidthTest {
    private fun sheet(width: Int, height: Int, cutout: Int): WindowHost {
        val host = WindowHost(width, height) {
            InWindowBottomSheet({}, Color.Black, Color.White, RectangleShape) {
                Box(Modifier.fillMaxWidth().height(200.dp).named("rows"))
            }
        }
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(cutout, 0, 0, 0))
            .build()
        ViewCompat.dispatchApplyWindowInsets(host.view, insets)
        host.settle()
        return host
    }

    @Test
    fun aSheetInTheMiddleIgnoresACutoutThatDoesNotReachIt() {
        val rows = sheet(1280, 800, cutout = 90)["rows"]
        assertEquals(320f, rows.left, 1f)
        assertEquals(960f, rows.right, 1f)
    }

    @Test
    fun aCutoutThatReachesIntoTheSheetIsLeftFree() {
        val rows = sheet(700, 900, cutout = 90)["rows"]
        assertEquals(90f, rows.left, 1f)
        assertEquals(670f, rows.right, 1f)
    }

    @Test
    fun aPhonesSheetStaysClearOfItsCutout() {
        val rows = sheet(500, 360, cutout = 40)["rows"]
        assertEquals(40f, rows.left, 1f)
        assertEquals(500f, rows.right, 1f)
    }
}
