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
package com.music.spotui.ui.screens

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.ZiroRed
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
import java.io.File
import java.time.Duration

/**
 * Checks that the bars floating above the mini player (the actions of Select mode and the genres of
 * Liked Songs) are drawn in the accent of the chosen theme with a text colour that reads on it. When
 * the `BARS_RENDER_OUT` environment variable names a folder, a picture for each theme is written there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class FloatingBarsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val themes = ThemeStore.NAMES.zip(ThemeStore.PALETTES)

    @After
    fun defaultTheme() {
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
    }

    @Test
    fun textReadsOnTheAccentOfEveryTheme() {
        for ((name, palette) in themes) {
            ThemeStore.apply(context, name, palette)
            val contrast = ThemeStore.contrast(ZiroRed.toArgb(), onAccent().toArgb())
            assertTrue("$name: $contrast", contrast >= 3.0)
        }
    }

    @Test
    fun theBarsAreDrawnInTheAccent() {
        val out = System.getenv("BARS_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        for ((name, palette) in if (out == null) themes.take(2) else themes) {
            ThemeStore.apply(context, name, palette)
            val picture = render {
                Column {
                    PlaylistSelectionBar(true, canRemove = true, onClose = {}, onAddToPlaylist = {}, onAddToQueue = {}, onRemove = {})
                    val genres = listOf("Pop", "Rock", "Chill").map { Filter(it, it) }
                    GenreFilterBar(true, genres, chosen = genres[1], onChoose = {}, onClose = {})
                }
            }
            val accent = ZiroRed.toArgb()
            val filled = (0 until picture.width).count { picture.getPixel(it, picture.height / 4) == accent }
            assertTrue("$name: $filled of ${picture.width}", filled > picture.width / 3)
            out?.let { folder -> File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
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
        val picture = Bitmap.createBitmap(WIDTH, view.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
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
