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
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import kotlin.math.ceil

/**
 * A small drawing kept as a picture. A decoration paints each of its flowers, leaves or gems once
 * with full detail and then only moves the pictures, so a rich decoration costs as little to
 * animate as a plain one. All lengths are in dp; [box] is the picture's place around its anchor.
 */
internal class Sprite(val bitmap: Bitmap, val box: RectF)

/** Makes sprites and draws them on a canvas whose unit is one dp. */
internal class Sprites(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * The picture called [name], [w] by [h] dp with its anchor at ([ax], [ay]). It is painted by
     * [draw], whose origin is the anchor, unless a decoration has already painted it.
     */
    fun make(name: String, w: Float, h: Float, ax: Float = w / 2, ay: Float = h / 2, draw: Brush.() -> Unit): Sprite {
        val key = "$name@$density"
        cache.get(key)?.let { return it }
        val scale = density * OVERSAMPLE
        val bitmap = Bitmap.createBitmap(ceil(w * scale).toInt().coerceAtLeast(1), ceil(h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(ax, ay)
        Brush(canvas).draw()
        val sprite = Sprite(bitmap, RectF(-ax, -ay, bitmap.width / scale - ax, bitmap.height / scale - ay))
        cache.put(key, sprite)
        return sprite
    }

    /** Draws [s] with its anchor at ([x], [y]), turned by [turn] degrees and scaled by [sx] and [sy]. */
    fun stamp(canvas: Canvas, s: Sprite, x: Float, y: Float, turn: Float = 0f, sx: Float = 1f, sy: Float = sx, alpha: Float = 1f) {
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        canvas.save()
        canvas.translate(x, y)
        if (turn != 0f) canvas.rotate(turn)
        if (sx != 1f || sy != 1f) canvas.scale(sx, sy)
        canvas.drawBitmap(s.bitmap, null, s.box, paint)
        canvas.restore()
    }

    private companion object {
        /** Extra sharpness, so a picture that is turned or slightly enlarged stays crisp. */
        const val OVERSAMPLE = 1.25f

        /** Pictures shared by every decoration on the screen, at most 10 MB of them. */
        val cache = object : LruCache<String, Sprite>(10 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Sprite): Int = value.bitmap.allocationByteCount
        }
    }
}

/** Painting helpers for sprites. The unit is one dp and the origin is the sprite's anchor. */
internal class Brush(val canvas: Canvas) {
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val oval = RectF()

    fun dot(x: Float, y: Float, r: Float, color: Int) {
        fill.shader = null
        fill.color = color
        canvas.drawCircle(x, y, r, fill)
    }

    fun oval(x: Float, y: Float, rx: Float, ry: Float, color: Int) {
        fill.shader = null
        fill.color = color
        oval.set(x - rx, y - ry, x + rx, y + ry)
        canvas.drawOval(oval, fill)
    }

    /** A circle that fades from the first colour at its middle, moved by ([ox], [oy]), to the last at its edge. */
    fun ball(x: Float, y: Float, r: Float, vararg colors: Int, ox: Float = 0f, oy: Float = 0f, reach: Float = 1f) {
        fill.color = -0x1000000
        fill.shader = RadialGradient(x + ox, y + oy, r * reach, colors, null, Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, r, fill)
        fill.shader = null
    }

    /** An oval shaded like [ball]. */
    fun egg(x: Float, y: Float, rx: Float, ry: Float, vararg colors: Int, ox: Float = 0f, oy: Float = 0f, reach: Float = 1f) {
        fill.color = -0x1000000
        fill.shader = RadialGradient(x + ox, y + oy, maxOf(rx, ry) * reach, colors, null, Shader.TileMode.CLAMP)
        oval.set(x - rx, y - ry, x + rx, y + ry)
        canvas.drawOval(oval, fill)
        fill.shader = null
    }

    /** A filled shape in one colour. */
    fun shape(color: Int, build: Path.() -> Unit) {
        fill.shader = null
        fill.color = color
        canvas.drawPath(Path().apply(build), fill)
    }

    /** A filled shape whose colour changes from ([x0], [y0]) to ([x1], [y1]). */
    fun shape(x0: Float, y0: Float, x1: Float, y1: Float, vararg colors: Int, build: Path.() -> Unit) {
        fill.color = -0x1000000
        fill.shader = LinearGradient(x0, y0, x1, y1, colors, null, Shader.TileMode.CLAMP)
        canvas.drawPath(Path().apply(build), fill)
        fill.shader = null
    }

    fun stroke(color: Int, width: Float, build: Path.() -> Unit) {
        line.color = color
        line.strokeWidth = width
        canvas.drawPath(Path().apply(build), line)
    }

    /** Runs [block] with the canvas turned by [degrees]. */
    inline fun turned(degrees: Float, block: () -> Unit) {
        canvas.save()
        canvas.rotate(degrees)
        block()
        canvas.restore()
    }
}
