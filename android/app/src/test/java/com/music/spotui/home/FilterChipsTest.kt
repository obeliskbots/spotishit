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
package com.music.spotui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.vibes.ChipStyle
import com.music.spotui.vibes.VibeSettings
import com.music.spotui.vibes.Vibes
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
import java.io.File
import java.time.Duration

/**
 * Checks the Home filter chip bar: where a chosen chip that is cut off scrolls to, how the chosen
 * style is stored, and that every style draws its chosen chip apart from the others. When the
 * `CHIPS_RENDER_OUT` environment variable names a folder, a picture of every style (at rest, part
 * way through a slide, and with Wrapped chosen) is written there for review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FilterChipsTest {
    private val colors = ChipColors(
        background = Color(0xFF121212),
        surface = Color(0xFF2A2A2A),
        text = Color(0xFFF4F4F4),
        muted = Color(0xFFB3B3B3),
        accent = Color(0xFF1ED760),
        outline = Color(0xFF535353),
        highlight = Color(0xFFFF5364),
    )

    private val items = filterChipItems(HomeFacet.entries.toList())

    @Test
    fun aChipThatShowsKeepsTheScrollWhereItIs() {
        assertEquals(120, revealScroll(start = 300f, end = 400f, current = 120, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipCutOffAtTheEndScrollsInWithRoomToSpare() {
        // The chip ends at 1000; the bar shows 0 to 900, so it moves to 1000 + 40 - 900.
        assertEquals(140, revealScroll(start = 880f, end = 1000f, current = 0, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipCutOffAtTheStartScrollsBackButNeverPastTheStart() {
        assertEquals(160, revealScroll(start = 200f, end = 300f, current = 400, viewport = 900, margin = 40f, max = 600))
        assertEquals(0, revealScroll(start = 16f, end = 100f, current = 50, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipWiderThanTheBarShowsItsStartAndTheScrollStaysInRange() {
        assertEquals(60, revealScroll(start = 100f, end = 1200f, current = 300, viewport = 900, margin = 40f, max = 600))
        assertEquals(600, revealScroll(start = 1500f, end = 1600f, current = 0, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun theFiltersKeepTheirOrderAndOnlyWrappedIsMarked() {
        assertEquals(listOf(ChipGlyph.ALL, ChipGlyph.MUSIC, ChipGlyph.PODCASTS, ChipGlyph.AUDIOBOOKS, ChipGlyph.WRAPPED), items.map { it.glyph })
        assertEquals(listOf(false, false, false, false, true), items.map { it.wrapped })
    }

    @Test
    fun theChosenStyleIsStoredAndReadBack() {
        val context = RuntimeEnvironment.getApplication()
        Vibes.save(context, VibeSettings(chips = ChipStyle.NEON))
        assertEquals("NEON", Vibes.prefs(context).getString("chip_style", null))
        // Reads the stored choices again as a new process would.
        reload(context)
        assertEquals(ChipStyle.NEON, Vibes.saved.chips)
        Vibes.save(context, VibeSettings())
        assertEquals(ChipStyle.GLASS, Vibes.saved.chips)
    }

    @Test
    fun glassIsTheStyleUntilOneIsChosenEvenOverAnEarlyTestValue() {
        val context = RuntimeEnvironment.getApplication()
        // A test build stored Classic under the old key while it was the default.
        Vibes.prefs(context).edit().clear().putString("chips", "CLASSIC").commit()
        reload(context)
        assertEquals(ChipStyle.GLASS, Vibes.saved.chips)
        Vibes.save(context, Vibes.saved)
        assertEquals(null, Vibes.prefs(context).getString("chips", null))
    }

    private fun reload(context: android.content.Context) {
        Vibes::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(Vibes, false)
        Vibes.load(context)
    }

    @Test
    fun everyStyleDrawsTheChosenChipApartFromTheOthers() {
        val rows = mutableListOf<Pair<String, Bitmap>>()
        for (style in ChipStyle.entries) {
            val rest = render(style, from = 1, to = 1, midwayMillis = null)
            val slide = render(style, from = 0, to = 2, midwayMillis = 70)
            val wrapped = render(style, from = 4, to = 4, midwayMillis = null)
            rows += "${style.label} · Music chosen" to rest
            rows += "${style.label} · sliding from All to Podcasts" to slide
            rows += "${style.label} · Wrapped chosen" to wrapped
            assertTrue("${style.label} drew nothing", distinctColours(rest) > 12)
        }
        val out = System.getenv("CHIPS_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        File(out).mkdirs()
        save(sheet(rows), File(out, "chip_styles.png"))
    }

    /** Draws the bar in [style] with [from] chosen, then chooses [to] and draws it [midwayMillis] later (or settled). */
    private fun render(style: ChipStyle, from: Int, to: Int, midwayMillis: Long?): Bitmap {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity)
        val chosen: MutableIntState = mutableIntStateOf(from)
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.8125f, 1f)) {
                FilterChipBar(
                    items = items,
                    selected = chosen.intValue,
                    onSelect = { chosen.intValue = it },
                    style = style,
                    colors = colors,
                    modifier = Modifier.fillMaxWidth().background(colors.background),
                )
            }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT))
        val looper = shadowOf(activity.mainLooper)
        looper.idleFor(Duration.ofMillis(800))
        if (to != from) {
            chosen.intValue = to
            looper.idleFor(Duration.ofMillis(midwayMillis ?: 1_000L))
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = view.measuredHeight.coerceAtLeast(1)
        view.layout(0, 0, WIDTH, height)
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF121212.toInt())
        view.draw(canvas)
        controller.pause().stop().destroy()
        return bitmap
    }

    private fun distinctColours(bitmap: Bitmap): Int {
        val seen = HashSet<Int>()
        for (y in 0 until bitmap.height step 3) for (x in 0 until bitmap.width step 3) seen += bitmap.getPixel(x, y) and 0xF0F0F0
        return seen.size
    }

    /** Stacks the pictures with a caption above each. */
    private fun sheet(rows: List<Pair<String, Bitmap>>): Bitmap {
        val caption = 54
        val height = rows.sumOf { it.second.height + caption }
        val out = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF000000.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9A9A9A.toInt(); textSize = 30f }
        var y = 0f
        for ((label, bitmap) in rows) {
            canvas.drawText(label, 24f, y + 38f, paint)
            y += caption
            canvas.drawBitmap(bitmap, 0f, y, null)
            y += bitmap.height
        }
        return out
    }

    private fun save(bitmap: Bitmap, file: File) {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val WIDTH = 1080
    }
}
