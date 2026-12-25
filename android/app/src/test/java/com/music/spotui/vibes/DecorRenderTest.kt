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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws every hanging decoration across a phone-wide band, as [VibeLayer] does. Each must show
 * something in every third of the width it is drawn on and stay inside the band the layer
 * reserves, which is [Decor.reach] tall. When the `DECOR_RENDER_OUT` environment variable names a folder, the pictures are
 * written there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DecorRenderTest {
    private val density = 2.625f
    private val width = 1080
    private val height = 480

    private fun render(decor: Decor, time: Float, background: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (background != 0) canvas.drawColor(background)
        VibeDecor(density).draw(canvas, decor, width.toFloat(), 94f, time, 0xFFB79CFF.toInt(), 0xFFFF8FB1.toInt())
        return bitmap
    }

    /** The layer cuts off what hangs below [Decor.reach], so at no moment and on no width may anything. */
    @Test
    fun nothingHangsBelowTheReach() {
        val top = 24
        for (decor in Decor.entries) {
            if (decor == Decor.NONE || decor == Decor.SEASONAL) continue
            val painter = VibeDecor(1f)
            for (screen in intArrayOf(360, 840)) {
                val bitmap = Bitmap.createBitmap(screen, 200, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                repeat(60) { painter.draw(canvas, decor, screen.toFloat(), top.toFloat(), it * 1.43f, 0xFFB79CFF.toInt(), 0xFFFF8FB1.toInt()) }
                val end = top + decor.reach.value.toInt()
                val below = IntArray(screen * (bitmap.height - end))
                bitmap.getPixels(below, 0, screen, 0, end, screen, bitmap.height - end)
                assertTrue("$decor hangs below ${decor.reach} on a width of $screen dp", below.all { it == 0 })
            }
        }
    }

    /** What a painter keeps between frames belongs to one width: turning the phone hangs everything anew. */
    @Test
    fun aPainterDrawsAnotherWidthLikeANewOne() {
        for (decor in Decor.entries) {
            if (decor == Decor.NONE || decor == Decor.SEASONAL) continue
            val used = VibeDecor(1f)
            picture(used, decor, 360)
            assertTrue("$decor keeps parts of the width before", picture(used, decor, 840).sameAs(picture(VibeDecor(1f), decor, 840)))
        }
    }

    private fun picture(painter: VibeDecor, decor: Decor, screen: Int): Bitmap =
        Bitmap.createBitmap(screen, 200, Bitmap.Config.ARGB_8888).also {
            painter.draw(Canvas(it), decor, screen.toFloat(), 24f, 1.7f, 0xFFB79CFF.toInt(), 0xFFFF8FB1.toInt())
        }

    @Test
    fun everyDecorationDrawsInsideItsBand() {
        val out = System.getenv("DECOR_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        for (decor in Decor.entries) {
            if (decor == Decor.NONE || decor == Decor.SEASONAL) continue
            for (time in floatArrayOf(1.7f, 23.4f)) {
                val bitmap = render(decor, time, 0)
                val row = IntArray(width)
                var lowest = 0
                val thirds = IntArray(3)
                for (y in 0 until height) {
                    bitmap.getPixels(row, 0, width, 0, y, width, 1)
                    for (x in 0 until width) if (row[x] ushr 24 > 24) { lowest = y; thirds[x * 3 / width]++ }
                }
                // The cobweb hangs in one corner and the crescent and clouds leave gaps; every other one spans the screen.
                val drawn = if (decor == Decor.COBWEB) thirds[2] else thirds.min()
                assertTrue("$decor draws too little: ${thirds.toList()}", drawn > 40)
                assertTrue("$decor reaches the end of its band", lowest < height - 1)
            }
            if (out != null) {
                val shown = render(decor, 6.3f, 0xFF12131A.toInt())
                File(out, "${decor.name}.png").outputStream().use { shown.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
