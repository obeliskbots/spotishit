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
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.dj.DjScreens
import com.music.spotui.home.drawChevron as homeChevron
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.extensions.Chevron
import com.music.spotui.ui.extensions.ChevronDirection
import com.music.spotui.ui.extensions.StoreGlyph
import com.music.spotui.ui.extensions.StoreIcon
import com.music.spotui.ui.theme.tightened
import com.music.spotui.ui.widget.WidgetConfigureActivity
import com.music.spotui.vibes.Kit
import com.music.spotui.vibes.KitSliderTrack
import com.music.spotui.vibes.drawChevron as kitChevron
import java.time.Duration
import kotlin.math.abs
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

/** What is drawn by hand in a layout that runs from right to left, as in Arabic. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class RightToLeftTest {
    private val ink = androidx.compose.ui.graphics.Color.White

    @Test
    fun arrowsAlongTheTextPointTheOtherWay() {
        val arrows = mapOf<String, @Composable () -> Unit>(
            "back of Settings" to { LineIcon("back", ink, SIDE.dp) },
            "chevron of Settings" to { LineIcon("chevron", ink, SIDE.dp) },
            "back of the extension pages" to { Chevron(ChevronDirection.Left, ink, SIDE.dp) },
            "chevron of the extension pages" to { Chevron(ChevronDirection.Right, ink, SIDE.dp) },
            "back of the store" to { StoreIcon(StoreGlyph.Back, ink, size = SIDE.dp) },
            "chevron of Home" to { Canvas(Modifier.fillMaxSize()) { homeChevron(ink) } },
            "chevron of Customize" to { Canvas(Modifier.fillMaxSize()) { kitChevron(ink, right = false) } },
        )
        val wrong = arrows.filterValues { icon ->
            val ltr = picture(LayoutDirection.Ltr, SIDE, SIDE, icon)
            val rtl = picture(LayoutDirection.Rtl, SIDE, SIDE, icon)
            different(ltr, rtl, mirrored = false) == 0 || different(ltr, rtl, mirrored = true) > 0
        }
        assertEquals(emptySet<String>(), wrong.keys)
    }

    /** From Android 13 the system does this as well, once it was told the app's language. */
    @Test
    @Config(sdk = [26, 28, 35], application = Application::class, qualifiers = "en-rUS-land")
    fun aPageRunsInTheDirectionOfTheChosenLanguage() {
        assertPage("a phone in English, nothing chosen", View.LAYOUT_DIRECTION_LTR, chosen = null)
        assertPage("a phone in English, the app in Arabic", View.LAYOUT_DIRECTION_RTL, chosen = "ar")
        RuntimeEnvironment.setQualifiers("ar-rEG-ldrtl-land")
        assertPage("a phone in Arabic, nothing chosen", View.LAYOUT_DIRECTION_RTL, chosen = null)
        assertPage("a phone in Arabic, the app in English", View.LAYOUT_DIRECTION_LTR, chosen = "en-US")
    }

    private fun assertPage(case: String, direction: Int, chosen: String?) {
        RuntimeEnvironment.setFontScale(1.3f)
        val choice = RuntimeEnvironment.getApplication().getSharedPreferences("spotishit_language", 0).edit().clear()
        if (chosen != null) choice.putString("tag", chosen).putBoolean("chosen", true)
        choice.commit()
        val page = Robolectric.buildActivity(WidgetConfigureActivity::class.java).create().get().resources.configuration
        assertEquals(case, direction, page.layoutDirection)
        assertEquals("$case: size of texts", 1.3f, page.fontScale)
        assertEquals("$case: held sideways", Configuration.ORIENTATION_LANDSCAPE, page.orientation)
    }

    @Test
    fun otherIconsStayAsTheyAre() {
        val icons = mapOf<String, @Composable () -> Unit>(
            "search" to { LineIcon("search", ink, SIDE.dp) },
            "next" to { LineIcon("next", ink, SIDE.dp) },
            "store search" to { StoreIcon(StoreGlyph.Search, ink, size = SIDE.dp) },
            "down" to { Chevron(ChevronDirection.Down, ink, SIDE.dp) },
        )
        val changed = icons.filterValues { icon ->
            different(picture(LayoutDirection.Ltr, SIDE, SIDE, icon), picture(LayoutDirection.Rtl, SIDE, SIDE, icon), mirrored = false) > 0
        }
        assertEquals(emptySet<String>(), changed.keys)
    }

    @Test
    fun aSliderFollowsTheFinger() {
        for (direction in LayoutDirection.entries) {
            var value by mutableFloatStateOf(0.5f)
            shown(direction, 226, 40, { KitSliderTrack(value, 40.dp, "Size", onFraction = { value = it }, onFinish = {}) }) { view ->
                val from = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float) = view.dispatchTouchEvent(MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, x, 20f, 0))
                send(MotionEvent.ACTION_DOWN, 63f)
                pass()
                send(MotionEvent.ACTION_UP, 63f)
                pass(600)
                // 13 px are half of the knob; the finger is at a quarter of the way from the left.
                assertEquals("$direction", if (direction == LayoutDirection.Ltr) 0.25f else 0.75f, value, 0.01f)
                val picture = picture(view)
                assertEquals("knob, $direction", Color.WHITE, picture.getPixel(63, 20))
                val green = Kit.Accent.toArgb()
                assertEquals("left, $direction", direction == LayoutDirection.Ltr, picture.getPixel(30, 20) == green)
                assertEquals("right, $direction", direction == LayoutDirection.Rtl, picture.getPixel(180, 20) == green)
            }
        }
    }

    /** Android 14 cut the end off a long name whose letters are spaced, where it is written from right to left. */
    @Test
    fun aLongNameKeepsItsEnd() {
        for (spacing in listOf(-0.35f, -1.2f)) {
            val (plain, mirrored) = LayoutDirection.entries.map { direction ->
                val picture = picture(direction, 300, 40) {
                    Box(Modifier.width(144.dp)) {
                        Text("Midnight Rivers (feat. Velvet Horizons) - Extended", color = ink, fontSize = 16.sp, letterSpacing = tightened(spacing.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                (0 until 300).filter { x -> (0 until 40).any { Color.alpha(picture.getPixel(x, it)) > 60 } }.let { it.last() - it.first() }
            }
            assertTrue("$spacing: $plain wide, $mirrored mirrored", abs(plain - mirrored) <= 6)
        }
    }

    /** The pages of the DJ are windows of their own, outside the theme of the app. */
    @Test
    @Config(qualifiers = "ar-ldrtl-mdpi")
    fun theDjPagesDoNotSpaceTheirLettersInArabic() {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        // Unit tests run without the manifest, which says so for the app.
        controller.get().applicationInfo.run { flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
        var spacing: TextUnit? = null
        val page = DjScreens.open(controller.get()) { spacing = LocalTextStyle.current.letterSpacing }
        pass()
        assertEquals(0.sp, spacing)
        page.dismiss()
        controller.pause().stop().destroy()
    }

    private fun picture(direction: LayoutDirection, width: Int, height: Int, content: @Composable () -> Unit): Bitmap {
        var picture: Bitmap? = null
        shown(direction, width, height, content) { picture = picture(it) }
        return picture!!.also { assertTrue("nothing drawn", (0 until width * height).any { i -> Color.alpha(it.getPixel(i % width, i / width)) > 128 }) }
    }

    private fun picture(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }

    private fun shown(direction: LayoutDirection, width: Int, height: Int, content: @Composable () -> Unit, block: (View) -> Unit) {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent { CompositionLocalProvider(LocalLayoutDirection provides direction) { content() } }
        controller.get().setContentView(view, ViewGroup.LayoutParams(width, height))
        pass()
        block(view)
        controller.pause().stop().destroy()
    }

    private fun pass(ms: Long = 200) = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms / 4)) }

    /** The number of points at which [b], or [b] [mirrored], differs clearly from [a]. */
    private fun different(a: Bitmap, b: Bitmap, mirrored: Boolean): Int = (0 until SIDE * SIDE).count { i ->
        val x = i % SIDE
        val y = i / SIDE
        abs(Color.alpha(a.getPixel(x, y)) - Color.alpha(b.getPixel(if (mirrored) SIDE - 1 - x else x, y))) > 64
    }

    private companion object {
        const val SIDE = 48
    }
}
