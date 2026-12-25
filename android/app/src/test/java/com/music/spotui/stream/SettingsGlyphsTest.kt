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

package com.music.spotui.stream

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Every Settings icon parses, stays inside its 24 unit grid with room for the line width, and
 * draws something. A sheet of all icons is written to build/reports/settings-glyphs.png so the
 * drawings can be looked at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SettingsGlyphsTest {
    @Test
    fun everyIconParsesAndStaysInsideItsGrid() {
        for (name in SettingsGlyphs.NAMES) {
            val path = SettingsGlyphs.path(name)
            assertNotNull("$name did not parse", path)
            val bounds = RectF()
            path!!.computeBounds(bounds, true)
            val margin = SettingsGlyphs.STROKE / 2f
            assertTrue("$name is empty", bounds.width() > 0f || bounds.height() > 0f)
            assertTrue(
                "$name leaves the grid: $bounds",
                bounds.left >= margin - 0.05f && bounds.top >= margin - 0.05f &&
                    bounds.right <= 24f - margin + 0.05f && bounds.bottom <= 24f - margin + 0.05f,
            )
        }
    }

    @Test
    fun everySoundKindUsedBySettingsHasAnIcon() {
        for (kind in 0..87) {
            val name = SettingsGlyphs.soundName(kind) ?: continue
            assertTrue("kind $kind maps to unknown icon $name", SettingsGlyphs.NAMES.contains(name))
        }
    }

    /** An arrow that opens a card is turned from pointing right, so its drawing must not be mirrored. */
    @Test
    fun theArrowOfAFoldedCardPointsDownInALayoutFromRightToLeft() {
        val context = RuntimeEnvironment.getApplication()
        // Unit tests run without the manifest, which says so for the app.
        context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val card = LinearLayout(context).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val head = LinearLayout(context)
        card.addView(head)
        card.addView(View(context))
        NowLayout.fold(card, head)
        card.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val arrow = head.getChildAt(head.childCount - 1) as ImageView
        assertEquals(View.LAYOUT_DIRECTION_RTL, head.layoutDirection)
        assertEquals(90f, arrow.rotation, 0f)
        assertEquals(View.LAYOUT_DIRECTION_LTR, arrow.drawable.layoutDirection)
    }

    @Test
    fun theIconsDrawAndASheetIsWritten() {
        val cell = 72
        val columns = 10
        val rows = (SettingsGlyphs.NAMES.size + columns - 1) / columns
        val sheet = Bitmap.createBitmap(cell * columns, cell * rows, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(24, 34, 37))
        SettingsGlyphs.NAMES.forEachIndexed { index, name ->
            val glyph = SettingsGlyphs(name, Color.WHITE, 48)
            val x = (index % columns) * cell + 12
            val y = (index / columns) * cell + 12
            glyph.setBounds(x, y, x + 48, y + 48)
            glyph.draw(canvas)
            var lit = 0
            for (px in x until x + 48 step 2) for (py in y until y + 48 step 2) if (Color.red(sheet.getPixel(px, py)) > 128) lit++
            assertTrue("$name draws nothing", lit > 4)
        }
        val out = File("build/reports").apply { mkdirs() }
        File(out, "settings-glyphs.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
