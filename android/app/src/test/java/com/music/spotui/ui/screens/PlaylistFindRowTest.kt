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
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The find row above the header of a playlist, pulled open. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class PlaylistFindRowTest {
    private val blue = CoverPaletteColors(Color(0xFF23337E), Color(0xFF223176), Color(0xFF1D2547))

    @Test
    fun noLineLiesBetweenTheRowAndTheHeader() {
        for (density in listOf(2.625f, 2.8125f, 3f, 3.375f, 3.5f)) {
            val page = draw(density)
            // Averaged over the margin beside the field, because gradients are drawn with a fine grain.
            val light = (0 until 600).map { y -> (0 until MARGIN).map { x -> page.getPixel(x, y).light() }.average() }
            val lines = (1 until light.size - 1).filter { light[it] < minOf(light[it - 1], light[it + 1]) - 4 }
            assertEquals("lines at density $density", emptyList<Int>(), lines)
        }
    }

    private fun Int.light() = (this shr 16 and 255) + (this shr 8 and 255) + (this and 255)

    private fun draw(density: Float): Bitmap {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CompositionLocalProvider(LocalDensity provides Density(density)) {
                val list = rememberLazyListState()
                val query = remember { mutableStateOf("") }
                val reveal = rememberFindBarReveal(list, query)
                LaunchedEffect(reveal.full) { reveal.shown = reveal.full }
                LazyColumn(Modifier.fillMaxSize().background(Color(0xFF101114)), list) {
                    playlistFindBarItem(reveal, query, mutableStateOf(blue))
                    item { Box(Modifier.fillMaxWidth().height(400.dp).playlistAmbience(blue)) }
                }
            }
        }
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofMillis(500))
        val root = controller.get().window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 2340)
        main.idleFor(Duration.ofMillis(500))
        return Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888).also {
            root.draw(Canvas(it))
            controller.pause().stop().destroy()
            main.idleFor(Duration.ofMillis(500))
        }
    }

    private companion object {
        const val MARGIN = 40
    }
}
