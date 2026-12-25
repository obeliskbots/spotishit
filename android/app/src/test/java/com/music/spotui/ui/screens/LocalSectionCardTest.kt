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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.music.spotui.local.LocalGroupRowDivider
import com.music.spotui.local.LocalGroupSectionHeader
import com.music.spotui.local.LocalGroupedCard
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SourceLanguageTables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The cards of the phone's own music, whose rows are separate items of the list. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class LocalSectionCardTest {
    /** The look decides how round the cards are, and tests that ran before can leave another one. */
    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(Looks.save(context, Looks.Look("Classic")))
        LookUi.init(context)
    }

    /** The artists were counted with the heading of their page in small letters, which German does not write. */
    @Test
    fun theCountOfTheArtistsIsWrittenLikeTheOthers() {
        SourceLanguageTables.inLanguage(RuntimeEnvironment.getApplication(), "de") {
            assertEquals("35 Künstler", localSummary(LocalLibraryTab.ARTISTS, 0, 0, 35, 0))
            assertEquals("1 Künstler", localSummary(LocalLibraryTab.ARTISTS, 0, 0, 1, 0))
            assertEquals("2 Songs · 1 Album", localSummary(LocalLibraryTab.ALL, 2, 1, 0, 0))
        }
    }

    private fun draw(content: @Composable () -> Unit): Bitmap {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { Box(Modifier.fillMaxSize().background(Color(0xFF802040))) { content() } }
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 2340)
        shadowOf(Looper.getMainLooper()).idle()
        return Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    @Test
    fun aLongListBuildsOnlyTheRowsOnScreen() {
        val songs = List(3_000) { "Song $it" }
        val built = HashSet<Int>()
        draw {
            LazyColumn {
                localSectionCard("songs", "Songs", songs, top = 12.dp) { i, song ->
                    built += i
                    Text(song, Modifier.padding(20.dp))
                }
            }
        }
        assertTrue("${built.size} rows were built", built.size in 5..60)
    }

    /** The softened edge of a rounded corner can come out one step lighter or darker in a second drawing. */
    private fun alike(one: Int, two: Int) = (0..24 step 8).all { kotlin.math.abs((one ushr it and 0xFF) - (two ushr it and 0xFF)) <= 1 }

    @Test
    fun theRowsLookLikeOneCard() {
        val songs = List(4) { "Song $it" }
        val whole = draw {
            LocalGroupedCard(Modifier.padding(top = 12.dp)) {
                LocalGroupSectionHeader("Songs", "4")
                songs.forEachIndexed { i, song ->
                    if (i > 0) LocalGroupRowDivider()
                    Text(song, Modifier.padding(20.dp))
                }
            }
        }
        val parts = draw {
            LazyColumn {
                localSectionCard("songs", "Songs", songs, top = 12.dp, countText = "4") { _, song -> Text(song, Modifier.padding(20.dp)) }
            }
        }
        assertTrue("the card is not drawn", whole.getPixel(540, 600) != whole.getPixel(540, 2000))
        val different = ArrayList<String>()
        for (y in 0 until 2340) for (x in 0 until 1080) {
            val one = whole.getPixel(x, y)
            val two = parts.getPixel(x, y)
            if (!alike(one, two)) different += "$x,$y %08x %08x".format(one, two)
        }
        assertTrue("${different.size} pixels differ: ${different.take(12)}", different.isEmpty())
    }
}
