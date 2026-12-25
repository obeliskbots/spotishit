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
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.ThemeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/**
 * Opens the Customize editor over a plain app screen and draws it on every part: each panel must
 * compose, lay out and draw. When the `CUSTOMIZE_RENDER_OUT` environment variable names a folder,
 * the pictures are written there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class CustomizeRenderTest {
    private val looper = shadowOf(Looper.getMainLooper())

    /**
     * Frames are drawn as the test clock passes them. Otherwise each frame moves the clock itself,
     * and an endless animation always has one more frame ready.
     */
    @Before
    fun framesFollowTheClock() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(40))
        runLeftoverComposeWork()
    }

    private fun settle() = repeat(3) { looper.idleFor(Duration.ofMillis(200)) }

    private fun draw(root: View): Bitmap {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 2340)
        looper.idle()
        return Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    /** The panel can close under the finger, and the colour of that moment was never chosen. */
    private fun aColourThatWasNotChosenGoesWithThePanel(ui: EditorUi, activity: ComponentActivity) {
        ui.show(Part.COLOURS)
        settle()
        val before = ThemeStore.map(ThemeStore.DEFAULT[0])
        ThemeStore.draft(activity, ColourMatch.around(0xFF3355FF.toInt()))
        assertNotEquals(before, ThemeStore.map(ThemeStore.DEFAULT[0]))
        ui.part = null
        // The panel is drawn until it has slid away.
        repeat(3) {
            settle()
            draw(activity.window.decorView)
        }
        assertEquals(before, ThemeStore.map(ThemeStore.DEFAULT[0]))
    }

    @Test
    fun everyPanelDraws() {
        val out = System.getenv("CUSTOMIZE_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val stage = CustomizeStage(activity)
        val app = ComposeView(activity).apply { setContent { Box(Modifier.fillMaxSize().background(Color(0xFF203040))) } }
        stage.addView(app, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.setContentView(stage)
        Customize.register(activity, stage)
        Customize.open(activity)
        settle()
        val ui = checkNotNull(CustomizeMode.ui) { "The editor did not open" }
        val root = activity.window.decorView
        for (part in listOf<Part?>(null) + Part.entries) {
            if (part == null) ui.part = null else ui.show(part)
            settle()
            val picture = draw(root)
            if (out != null) File(out, "${part?.name ?: "START"}.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            // The panel below the app is not one flat colour: its choices were drawn.
            val colours = HashSet<Int>()
            for (y in 1300 until 2340 step 8) for (x in 0 until 1080 step 8) colours += picture.getPixel(x, y)
            assertTrue("$part shows ${colours.size} colours", colours.size > 12)
        }
        aColourThatWasNotChosenGoesWithThePanel(ui, activity)
        // Nothing was changed, so Cancel closes the editor without asking.
        Editor(ui, activity).cancel()
        assertFalse(ui.confirmDiscard)
        assertEquals(Closing.BACK, ui.closing)
        controller.pause().stop().destroy()
    }
}
