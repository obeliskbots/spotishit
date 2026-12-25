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
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * The bulbs of the fairy lights. They hang still and only their brightness changes, so their parts are
 * painted once, in white, into one small picture. All bulbs are then drawn from it in a single step
 * with the colours of the moment.
 */
internal class VibeBulbs(private val density: Float) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** The corners of every part of every bulb on the screen and in the picture, and their colours. */
    private var corners = FloatArray(0)
    private var pieces = FloatArray(0)
    private var colors = IntArray(0)
    private var triangles = ShortArray(0)

    /** Hangs [count] bulbs. [hook] gives the place of bulb number i in pixels and its tilt in radians. */
    fun hang(count: Int, hook: (Int, (Float, Float, Float) -> Unit) -> Unit) {
        if (paint.shader == null) paint.shader = BitmapShader(picture(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val quads = count * PARTS.size
        corners = FloatArray(quads * 8)
        pieces = FloatArray(quads * 8)
        colors = IntArray(quads * 4)
        triangles = ShortArray(quads * 6) { (it / 6 * 4 + QUAD[it % 6]).toShort() }
        for (i in 0 until count) hook(i) { x, y, tilt ->
            var left = 0f
            for ((p, part) in PARTS.withIndex()) {
                val at = (i * PARTS.size + p) * 8
                for (c in 0 until 4) {
                    val across = if (c % 2 == 0) part.left else part.right
                    val down = if (c < 2) part.top else part.bottom
                    corners[at + c * 2] = x + (across * cos(tilt) - down * sin(tilt)) * density
                    corners[at + c * 2 + 1] = y + (across * sin(tilt) + down * cos(tilt)) * density
                    pieces[at + c * 2] = (left + across - part.left) * density * OVERSAMPLE
                    pieces[at + c * 2 + 1] = (down - part.top) * density * OVERSAMPLE
                }
                left += part.width()
            }
        }
    }

    /** Draws the bulbs. [color] gives the colour of a part of bulb number i, by its place in [PARTS]. */
    fun draw(canvas: Canvas, color: (Int, Int) -> Int) {
        if (colors.isEmpty()) return
        for (q in 0 until colors.size / 4) colors.fill(color(q / PARTS.size, q % PARTS.size), q * 4, q * 4 + 4)
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, corners.size, corners, 0, pieces, 0, colors, 0, triangles, 0, triangles.size, paint,
        )
    }

    /** The parts side by side, each on its own piece of [PARTS]. */
    private fun picture(): Bitmap {
        val scale = density * OVERSAMPLE
        val picture = Bitmap.createBitmap(
            ceil(PARTS.sumOf { it.width().toDouble() } * scale).toInt(),
            ceil(PARTS.maxOf { it.height() } * scale).toInt(),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(picture)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
        canvas.scale(scale, scale)
        for ((p, part) in PARTS.withIndex()) {
            val shape = RectF(part).apply { inset(ROOM, ROOM); offsetTo(ROOM, ROOM) }
            if (p == SOCKET) canvas.drawRect(shape, white) else canvas.drawOval(shape, white)
            canvas.translate(part.width(), 0f)
        }
        return picture
    }

    companion object {
        const val HALO = 0
        const val GLOW = 1
        const val GLASS = 2
        const val SHINE = 3
        const val SOCKET = 4

        /** Free room around each part in dp, so its soft edge is complete and never meets the next part. */
        private const val ROOM = 1f

        /** Extra sharpness, because the bulbs hang at an angle. */
        private const val OVERSAMPLE = 2f

        /** The corners of a part that make up its two triangles. */
        private val QUAD = intArrayOf(0, 1, 2, 2, 1, 3)

        private fun part(left: Float, top: Float, right: Float, bottom: Float) = RectF(left, top, right, bottom).apply { inset(-ROOM, -ROOM) }

        /** Where each part lies below the hook, in dp, in the order in which they cover each other. */
        private val PARTS = arrayOf(
            part(-9f, -2.5f, 9f, 15.5f),
            part(-5.5f, 1f, 5.5f, 12f),
            part(-2.6f, 2.2f, 2.6f, 10.5f),
            part(-1f, 3.6f, 0.4f, 6.4f),
            part(-1.7f, 0.6f, 1.7f, 3f),
        )
    }
}
