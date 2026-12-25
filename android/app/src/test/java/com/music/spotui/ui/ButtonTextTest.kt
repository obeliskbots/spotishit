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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.vibes.Design
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A button filled with the theme's own colour has writing that reads on it, in light themes as in dark ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class ButtonTextTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @After
    fun defaultTheme() {
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
    }

    @Test
    fun theButtonForTheMusicFilesReads() {
        for (name in listOf("Pitch Black", "Daylight", "Paper")) {
            ThemeStore.apply(context, name, Design.ALL.first { it.name == name }.palette)
            val picture = render { LocalPermissionCard() }
            val fill = AppPalette.toArgb()
            // The button is the last thing on the card, and filled over a good part of its width.
            val row = (picture.height - 1 downTo 0).first { y -> (0 until picture.width).count { picture.getPixel(it, y) == fill } > 100 }
            val left = (0 until picture.width).first { picture.getPixel(it, row) == fill }
            val right = (0 until picture.width).last { picture.getPixel(it, row) == fill }
            val written = (row - 60..row).sumOf { y ->
                (left..right).count { ThemeStore.contrast(fill, picture.getPixel(it, y)) >= 4.5 }
            }
            assertTrue("$name: $written", written > 150)
        }
    }

    private fun render(content: @Composable () -> Unit): Bitmap {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(controller.get()).apply { setContent(content) }
        controller.get().setContentView(view, ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, WIDTH, view.measuredHeight)
        val picture = Bitmap.createBitmap(WIDTH, view.measuredHeight, Bitmap.Config.ARGB_8888)
        Canvas(picture).also { canvas ->
            canvas.drawColor(ThemeStore.map(ThemeStore.DEFAULT[0]))
            view.draw(canvas)
        }
        controller.pause().stop().destroy()
        return picture
    }

    private companion object {
        const val WIDTH = 800
    }
}
