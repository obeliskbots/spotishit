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
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.screens.LibrarySearchBarRow
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search of the library page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibrarySearchTest {

    /** Back left the whole page while words were typed; now it closes the search, then leaves the page. */
    @Test
    fun backClosesTheSearchBeforeThePage() {
        runLeftoverComposeWork()
        val steps = mutableListOf<String>()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            var open by remember { mutableStateOf(true) }
            BackHandler { steps += "page" }
            CompositionLocalProvider(LocalContext provides withoutTexts(controller.get())) {
                LibrarySearchBarRow(
                    searchActive = open,
                    query = "low",
                    onQueryChange = {},
                    onCloseSearch = {
                        steps += "search"
                        open = false
                    },
                    closeLabel = "Close library search",
                    placeholderText = "Search your library",
                )
            }
        }
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            controller.get().onBackPressedDispatcher.onBackPressed()
        }
        assertEquals(listOf("search", "page"), steps)
        controller.pause().stop().destroy()
    }

    /** With the phone's largest text the lower half of the words was outside the field. */
    @Test
    @Config(sdk = [28])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextFitsInTheField() {
        val usual = heightOfWords(1f)
        val large = heightOfWords(2f)
        assertTrue("$usual rows of pixels at the usual size, $large at twice the size", usual > 5 && large >= usual * 1.7f)
    }

    /** The rows of pixels in which the words "lg" of the search field are drawn. */
    private fun heightOfWords(fontScale: Float): Int {
        RuntimeEnvironment.setFontScale(fontScale)
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CompositionLocalProvider(LocalContext provides withoutTexts(controller.get())) {
                Box(Modifier.size(300.dp, 64.dp)) {
                    LibrarySearchBarRow(false, "lg", {}, {}, "Close library search", "Search your library")
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        val view = controller.get().findViewById<View>(android.R.id.content)
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val scale = view.resources.displayMetrics.density
        val words = (106 * scale).toInt()..(170 * scale).toInt()
        val empty = (200 * scale).toInt()
        val field = picture.getPixel(empty, (32 * scale).toInt())
        val rows = (0 until (64 * scale).toInt()).count { y -> picture.getPixel(empty, y) == field && words.any { picture.getPixel(it, y) != field } }
        controller.pause().stop().destroy()
        return rows
    }

    /** Unit tests have no string resources, for which the text field asks. */
    @Suppress("DEPRECATION")
    private fun withoutTexts(context: Context): Context = object : ContextWrapper(context) {
        private val empty = object : Resources(context.assets, context.resources.displayMetrics, context.resources.configuration) {
            override fun getText(id: Int): CharSequence = ""
        }

        override fun getResources(): Resources = empty
    }
}
