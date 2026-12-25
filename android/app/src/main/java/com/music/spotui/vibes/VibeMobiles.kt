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

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import com.music.spotui.vibes.VibeDecor.Companion.blend
import com.music.spotui.vibes.VibeDecor.Companion.darker
import com.music.spotui.vibes.VibeDecor.Companion.rand
import com.music.spotui.vibes.VibeDecor.Companion.withAlpha
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * The decorations of things that hang on threads or float at the top of the screen: paper cranes,
 * candles, northern lights, crystals, planets, stage lights, records and dreamcatchers. The canvas
 * unit is one dp here, and longer threads hang where the page's title and buttons leave room.
 */
internal class VibeMobiles(private val sprites: Sprites) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val box = RectF()

    private fun hollow(u: Float): Float = exp(-((u - 0.64f) / 0.13f).pow(2))

    /** The length of thread number [i] at [u] across the screen. */
    private fun drop(i: Int, u: Float, salt: Int): Float = 5f + 13f * rand(i, salt) + 26f * hollow(u)

    /** A thread of [len] dp below the hook, which reaches [above] dp up to the edge of the screen. */
    private fun thread(canvas: Canvas, len: Float, color: Int, width: Float = 0.6f, above: Float = 0f) {
        line.color = color
        line.strokeWidth = width
        canvas.drawLine(0f, -above, 0f, len, line)
    }

    private val glow by lazy {
        sprites.make("glow", 40f, 40f) { ball(0f, 0f, 20f, 0x8CFFFFFF.toInt(), 0x3DFFFFFF, 0x12FFFFFF, 0) }
    }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val filters = HashMap<Int, android.graphics.PorterDuffColorFilter>()

    /** A soft light of [color] with radius [r]. */
    private fun light(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, strength: Float) {
        if (filters.size > 24) filters.clear()
        tint.colorFilter = filters.getOrPut(color) { android.graphics.PorterDuffColorFilter(color or -0x1000000, PorterDuff.Mode.SRC_IN) }
        tint.alpha = (255 * strength.coerceIn(0f, 1f)).toInt()
        box.set(x - r, y - r, x + r, y + r)
        canvas.drawBitmap(glow.bitmap, null, box, tint)
    }

    private fun sparkle(canvas: Canvas, x: Float, y: Float, size: Float, alpha: Float) {
        if (alpha <= 0.03f) return
        line.color = withAlpha(-1, alpha)
        line.strokeWidth = 0.7f
        canvas.drawLine(x - size, y, x + size, y, line)
        canvas.drawLine(x, y - size, x, y + size, line)
        fill.color = withAlpha(-1, alpha)
        canvas.drawCircle(x, y, size * 0.28f, fill)
    }

    // ---- Paper cranes ------------------------------------------------------------------------

    /** A folded crane seen from the side. Each part is split along its fold into a light and a dark half. */
    private fun crane(name: String, paper: Int): Sprite = sprites.make("crane-$name", 34f, 30f, 17f, 17f) {
        val lit = blend(paper, -1, 0.42f)
        val dim = darker(paper, 0.72f)
        val dark = darker(paper, 0.52f)
        fun facet(color: Int, vararg p: Float) = shape(color) {
            moveTo(p[0], p[1])
            for (k in 2 until p.size step 2) lineTo(p[k], p[k + 1])
            close()
        }
        // The far wing, the tail and the neck with its bent head.
        facet(dim, -1f, 1f, 5.5f, 1f, 8.6f, -14f)
        facet(dark, 2f, 1f, 5.5f, 1f, 8.6f, -14f)
        facet(paper, -4.5f, 1.6f, -2f, 5.6f, -15f, -6.5f)
        facet(dim, -2f, 5.6f, -4f, 5.4f, -15f, -6.5f)
        facet(lit, 3.4f, 1.6f, 5f, 4.6f, 12.6f, -7.6f)
        facet(paper, 5f, 4.6f, 3.2f, 5.6f, 12.6f, -7.6f)
        facet(dim, 12.6f, -7.6f, 11.4f, -5.4f, 16f, -4.2f)
        // The body, then the near wing over it.
        facet(paper, -5f, 1.2f, 0f, 8.6f, 0f, 1f)
        facet(dim, 5f, 1.2f, 0f, 8.6f, 0f, 1f)
        facet(lit, -5f, 1.4f, 0.6f, 2.2f, -7.2f, -15f)
        facet(paper, 0.6f, 2.2f, 4.2f, 1.4f, -7.2f, -15f)
        stroke(withAlpha(-1, 0.55f), 0.3f) { moveTo(0.6f, 2.2f); lineTo(-7.2f, -15f) }
    }

    private val cranes by lazy {
        intArrayOf(0xFFE8505B.toInt(), 0xFFF9D56E.toInt(), 0xFF14B1AB.toInt(), 0xFFF3ECC2.toInt(), 0xFF7C83FD.toInt(), 0xFFFF9BB3.toInt())
            .mapIndexed { i, c -> crane("$i", c) }
    }

    fun paperCranes(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 39f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val x = (i + 0.45f) * gap
            val len = drop(i, x / w, 101) + 12f
            canvas.save()
            canvas.translate(x, top)
            canvas.rotate(sin(time * 0.6f + i * 1.7f) * 2.4f)
            thread(canvas, len, 0x99FFFFFF.toInt(), 0.45f, top)
            // Each crane turns slowly on its thread, one way and back.
            val turn = cos(time * 0.42f + i * 1.9f)
            val face = if (turn >= 0f) 0.3f + 0.7f * turn else -0.3f + 0.7f * turn
            sprites.stamp(canvas, cranes[(i * 5 + 1) % cranes.size], 0f, len, 5f * sin(time * 0.8f + i), face * 0.82f, 0.82f)
            canvas.restore()
        }
    }

    // ---- Floating candles --------------------------------------------------------------------

    private fun candle(index: Int, h: Float): Sprite = sprites.make("candle-$index", 12f, h + 4f, 6f, 2f) {
        shape(-3.4f, 0f, 3.4f, 0f, 0xFFB79A6A.toInt(), 0xFFFFF4D6.toInt(), 0xFFF2DDAE.toInt(), 0xFF8E6E42.toInt()) {
            addRoundRect(-3.3f, 0.4f, 3.3f, h, 1.4f, 1.4f, Path.Direction.CW)
        }
        // The wax is lit through at the top and dark at the foot.
        shape(0f, 0f, 0f, h, 0xB3FFC46B.toInt(), 0x33FFB347, 0x00000000, 0x59301A08) {
            addRoundRect(-3.3f, 0.4f, 3.3f, h, 1.4f, 1.4f, Path.Direction.CW)
        }
        for (k in 0..2) {
            val x = -2.4f + k * 2.3f + rand(k, 103 + index)
            val run = 3f + 6f * rand(k, 105 + index)
            shape(0xFFFFF0CC.toInt()) { addRoundRect(x - 0.7f, 0.2f, x + 0.7f, run, 0.7f, 0.7f, Path.Direction.CW) }
        }
        oval(0f, 0.8f, 3.1f, 0.9f, 0xFFFFE3A3.toInt())
        stroke(0xFF3A2A1C.toInt(), 0.6f) { moveTo(0f, 0.6f); lineTo(0.2f, -1.4f) }
    }

    private val candles by lazy { listOf(candle(0, 17f), candle(1, 23f), candle(2, 13f)) }

    fun floatingCandles(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 25f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val x = (i + 0.5f) * gap + (rand(i, 107) - 0.5f) * 9f
            val size = 0.62f + 0.4f * rand(i, 109) + 0.12f * hollow(x / w)
            val y = top + 7f + 11f * rand(i, 111) + 24f * hollow(x / w) + 1.8f * sin(time * 0.7f + i * 2.1f)
            val flicker = 0.84f + 0.1f * sin(time * 9f + i * 3f) + 0.06f * sin(time * 17f + i)
            light(canvas, x, y - 3f * size, 25f * size * flicker, 0xFFFFA83D.toInt(), 0.95f)
            sprites.stamp(canvas, candles[i % 3], x, y, sx = size)
            // The flame leans with the air and is brightest near the wick.
            val lean = 0.9f * sin(time * 3.1f + i * 1.3f) + 0.4f * sin(time * 7.7f + i)
            val tall = 7.4f * flicker
            canvas.save()
            canvas.translate(x, y - 1f * size)
            canvas.scale(size, size)
            flame(canvas, 2.1f, tall, lean, 0xF2FF9A2E.toInt())
            flame(canvas, 1.45f, tall * 0.76f, lean * 0.8f, 0xFFFFD75E.toInt())
            flame(canvas, 0.8f, tall * 0.48f, lean * 0.5f, 0xFFFFFBE8.toInt())
            canvas.restore()
        }
    }

    private fun flame(canvas: Canvas, w: Float, h: Float, lean: Float, color: Int) {
        path.reset()
        path.moveTo(0f, 0.4f)
        path.cubicTo(w * 1.25f, 0.2f, w, -h * 0.5f, lean, -h)
        path.cubicTo(-w, -h * 0.5f, -w * 1.25f, 0.2f, 0f, 0.4f)
        fill.color = color
        canvas.drawPath(path, fill)
    }

    // ---- Northern lights ---------------------------------------------------------------------

    /**
     * One ray of light, bright at its lower edge and fading upwards. It also fades to both sides,
     * so rays that overlap by half add up to an even curtain.
     */
    private fun ray(name: String, low: Int, high: Int): Sprite = sprites.make("ray-$name", 8f, 60f, 4f, 0f) {
        fill.color = -0x1000000
        fill.shader = LinearGradient(
            0f, 0f, 0f, 60f,
            intArrayOf(withAlpha(high, 0f), withAlpha(high, 0.42f), withAlpha(blend(high, low, 0.6f), 0.62f), withAlpha(low, 0.95f), withAlpha(low, 0f)),
            floatArrayOf(0f, 0.3f, 0.62f, 0.88f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(-4f, 0f, 4f, 60f, fill)
        fill.shader = LinearGradient(-4f, 0f, 4f, 0f, intArrayOf(0, -0x1000000, 0), null, Shader.TileMode.CLAMP)
        fill.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        canvas.drawRect(-4f, 0f, 4f, 60f, fill)
        fill.xfermode = null
        fill.shader = null
    }

    private val rays by lazy {
        listOf(
            ray("green", 0xFF4DFFB0.toInt(), 0xFF7A5CFF.toInt()),
            ray("teal", 0xFF3DE8FF.toInt(), 0xFFFF5CC8.toInt()),
        )
    }
    private val add = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }

    fun northernLights(canvas: Canvas, w: Float, top: Float, time: Float) {
        for (i in 0 until (w / 14f).toInt()) {
            val twinkle = 0.35f + 0.45f * sin(time * (1f + rand(i, 113)) + i * 3f)
            fill.color = withAlpha(-1, twinkle.coerceAtLeast(0.1f))
            canvas.drawCircle(rand(i, 115) * w, rand(i, 117) * (top + 34f), 0.35f + 0.45f * rand(i, 119), fill)
        }
        // Two curtains of rays fold over each other. Each ray's length and light follow slow waves.
        for (layer in 0..1) {
            val step = 4f
            var x = -step
            var i = 0
            while (x < w + step) {
                val u = x / 57f + layer * 2.3f
                val fold = sin(u + time * 0.32f) + 0.55f * sin(u * 2.3f - time * 0.47f) + 0.25f * sin(u * 5.1f + time * 0.8f)
                val foot = top + 25f + 10f * fold - layer * 7f + 20f * hollow(x / w)
                val head = -6f + 5f * sin(u * 1.7f + time * 0.3f)
                val strength = 0.5f + 0.3f * sin(u * 3.1f - time * 0.9f) + 0.2f * sin(u * 9f + time * 1.7f)
                add.alpha = (255 * (0.12f + 0.38f * strength).coerceIn(0.04f, 0.6f)).toInt()
                box.set(x - step, head, x + step, foot)
                canvas.drawBitmap(rays[layer].bitmap, null, box, add)
                x += step
                i++
            }
        }
    }

    // ---- Crystals ----------------------------------------------------------------------------

    /** A cut gem made of flat faces. [outline] is walked clockwise and each side gets a face to the [table]. */
    private fun gem(name: String, hue: Int, outline: FloatArray, table: FloatArray, h: Float): Sprite = sprites.make("gem-$name", 20f, h + 3f, 10f, 1f) {
        val n = outline.size / 2
        for (k in 0 until n) {
            val a = k * 2
            val b = (k + 1) % n * 2
            val tone = when (k % 4) { 0 -> blend(hue, -1, 0.72f); 1 -> blend(hue, -1, 0.3f); 2 -> darker(hue, 0.78f); else -> blend(hue, -1, 0.5f) }
            shape(withAlpha(tone, 0.94f)) {
                moveTo(outline[a], outline[a + 1]); lineTo(outline[b], outline[b + 1])
                lineTo(table[b], table[b + 1]); lineTo(table[a], table[a + 1]); close()
            }
        }
        shape(-4f, 0f, 5f, h, 0xF2FFFFFF.toInt(), withAlpha(blend(hue, -1, 0.35f), 0.95f), withAlpha(blend(hue, 0xFFFF9BE8.toInt(), 0.5f), 0.95f), withAlpha(blend(hue, 0xFF8BF3FF.toInt(), 0.5f), 0.95f)) {
            moveTo(table[0], table[1])
            for (k in 1 until n) lineTo(table[k * 2], table[k * 2 + 1])
            close()
        }
        stroke(0x99FFFFFF.toInt(), 0.35f) {
            for (k in 0 until n) { moveTo(outline[k * 2], outline[k * 2 + 1]); lineTo(table[k * 2], table[k * 2 + 1]) }
            moveTo(table[0], table[1])
            for (k in 1 until n) lineTo(table[k * 2], table[k * 2 + 1])
            close()
        }
    }

    private val gems by lazy {
        fun drop(k: Float, dy: Float) = floatArrayOf(0f, 1f + dy, 3f * k, 5f + dy * 0.5f, 6.2f * k, 11f, 4.4f * k, 16.4f - dy * 0.4f, 0f, 19f - dy, -4.4f * k, 16.4f - dy * 0.4f, -6.2f * k, 11f, -3f * k, 5f + dy * 0.5f)
        fun spear(k: Float, dy: Float) = floatArrayOf(0f, 0.6f + dy, 3.4f * k, 4.6f + dy * 0.6f, 2.6f * k, 17f, 0f, 25f - dy * 2f, -2.6f * k, 17f, -3.4f * k, 4.6f + dy * 0.6f)
        fun round(k: Float) = FloatArray(16) { i ->
            val a = PI.toFloat() / 8 + (i / 2) * PI.toFloat() / 4
            if (i % 2 == 0) sin(a) * 6.4f * k else 7.4f - cos(a) * 6.4f * k
        }
        listOf(
            gem("drop", 0xFFA9C8FF.toInt(), drop(1f, 0f), drop(0.52f, 4.4f), 20f),
            gem("spear", 0xFFD7B6FF.toInt(), spear(1f, 0f), spear(0.45f, 3.4f), 26f),
            gem("round", 0xFFFFC4E4.toInt(), round(1f), round(0.55f), 14f),
        )
    }

    fun crystals(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 23f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val x = (i + 0.5f) * gap
            val len = drop(i, x / w, 121)
            canvas.save()
            canvas.translate(x, top)
            canvas.rotate(sin(time * 0.65f + i * 1.5f) * 2.6f)
            thread(canvas, len, 0x80E8ECFF.toInt(), 0.4f, top)
            // Small beads along the thread.
            fill.color = 0xE6F4F6FF.toInt()
            var at = 2f
            while (at < len - 1f) { canvas.drawCircle(0f, at, 0.85f, fill); at += 4.2f }
            val kind = (i * 2 + i / 3) % 3
            val size = 0.62f + 0.26f * rand(i, 123)
            light(canvas, 0f, len + 9f * size, 16f * size, 0xFFBFD2FF.toInt(), 0.5f)
            // The gem turns, which narrows it a little and moves its light.
            val turn = sin(time * 0.55f + i * 2.2f)
            sprites.stamp(canvas, gems[kind], 0f, len, 0f, size * (0.86f + 0.14f * turn), size)
            val flash = sin(time * 1.5f + i * 2.7f).coerceAtLeast(0f).pow(5)
            sparkle(canvas, 2.6f * size * turn, len + 7f * size, 4.6f * size, flash)
            canvas.restore()
        }
    }

    // ---- Planets -----------------------------------------------------------------------------

    private fun planet(name: String, r: Float, light: Int, main: Int, dark: Int, surface: Brush.(Float) -> Unit = {}): Sprite =
        sprites.make("planet-$name", r * 4.6f, r * 3f, r * 2.3f, r * 1.5f) {
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(0f, 0f, r, Path.Direction.CW) })
            dot(0f, 0f, r, main)
            surface(r)
            // Light from the upper left, night on the lower right.
            ball(0f, 0f, r * 1.02f, withAlpha(light, 0.75f), withAlpha(light, 0f), withAlpha(dark, 0.35f), withAlpha(darker(dark, 0.35f), 0.94f), ox = -r * 0.45f, oy = -r * 0.5f, reach = 1.62f)
            canvas.restore()
        }

    private val planets by lazy {
        listOf(
            planet("mercury", 3.6f, 0xFFF2E6D8.toInt(), 0xFFA8998A.toInt(), 0xFF5A4E46.toInt()) { r -> for (k in 0 until 7) dot((rand(k, 125) - 0.5f) * r * 1.7f, (rand(k, 127) - 0.5f) * r * 1.7f, r * 0.16f, 0x4D4A4038) },
            planet("venus", 5.4f, 0xFFFFF3C9.toInt(), 0xFFE8B45C.toInt(), 0xFF9A5B1E.toInt()) { r -> for (k in -3..3) oval(0f, k * r * 0.3f + 0.4f, r, r * 0.1f, 0x40FFF0C0) },
            planet("earth", 6.2f, 0xFFDDF3FF.toInt(), 0xFF2A6FE0.toInt(), 0xFF0B2A66.toInt()) { r ->
                shape(0xFF3FAE5A.toInt()) { moveTo(-r * 0.7f, -r * 0.6f); quadTo(0f, -r * 0.9f, 0f, -r * 0.3f); quadTo(-r * 0.2f, r * 0.1f, -r * 0.5f, -r * 0.05f); close() }
                shape(0xFF4DB865.toInt()) { moveTo(r * 0.1f, r * 0.05f); quadTo(r * 0.75f, -r * 0.1f, r * 0.6f, r * 0.5f); quadTo(r * 0.3f, r * 0.95f, r * 0.12f, r * 0.45f); close() }
                oval(-r * 0.1f, -r * 0.45f, r * 0.62f, r * 0.09f, 0xB3FFFFFF.toInt())
                oval(r * 0.25f, r * 0.28f, r * 0.55f, r * 0.08f, 0x99FFFFFF.toInt())
                oval(-r * 0.5f, r * 0.5f, r * 0.4f, r * 0.07f, 0x99FFFFFF.toInt())
            },
            planet("mars", 4.8f, 0xFFFFD2B0.toInt(), 0xFFD8562E.toInt(), 0xFF6E1F10.toInt()) { r -> oval(0f, r * 0.1f, r * 0.7f, r * 0.14f, 0x59701C0C); oval(-r * 0.2f, -r * 0.86f, r * 0.36f, r * 0.13f, 0xE6FFFFFF.toInt()) },
            planet("jupiter", 9.6f, 0xFFFFF4DE.toInt(), 0xFFE2BE93.toInt(), 0xFF6B3F22.toInt()) { r ->
                for ((y, c) in listOf(-0.66f to 0x80A86F46.toInt(), -0.3f to 0xB3B5673A.toInt(), 0.02f to 0x66FFF2DA, 0.34f to 0xB3A9603A.toInt(), 0.66f to 0x80C08A5E.toInt())) oval(0f, y * r, r * 1.05f, r * 0.12f, c)
                oval(r * 0.34f, r * 0.38f, r * 0.24f, r * 0.14f, 0xFFC5432A.toInt())
            },
            planet("saturn", 7.4f, 0xFFFFF6DA.toInt(), 0xFFE9CD8C.toInt(), 0xFF7A5624.toInt()) { r -> for (k in -2..2) oval(0f, k * r * 0.36f, r * 1.05f, r * 0.09f, 0x59B98B4C) },
            planet("neptune", 6.4f, 0xFFD9F4FF.toInt(), 0xFF3D7BFF.toInt(), 0xFF14286E.toInt()) { r -> oval(-r * 0.1f, -r * 0.2f, r * 0.8f, r * 0.07f, 0x80CFEFFF.toInt()); oval(r * 0.2f, r * 0.35f, r * 0.5f, r * 0.06f, 0x66CFEFFF) },
        )
    }

    /** Half of Saturn's ring: the part behind the planet or the part in front of it. */
    private fun ring(front: Boolean): Sprite = sprites.make("ring-$front", 36f, 14f) {
        for ((r, c, thick) in listOf(Triple(15.6f, 0xFFF3DDA8.toInt(), 2.2f), Triple(12.9f, 0xFFC79C5B.toInt(), 1.8f), Triple(11f, 0xFFF0D59A.toInt(), 1.1f))) {
            stroke(withAlpha(c, 0.94f), thick * 0.62f) { addArc(-r, -r * 0.27f, r, r * 0.27f, if (front) 0f else 180f, 180f) }
        }
    }

    private val ringBack by lazy { ring(false) }
    private val ringFront by lazy { ring(true) }

    fun planetMobile(canvas: Canvas, w: Float, top: Float, time: Float) {
        for (i in 0 until (w / 12f).toInt()) {
            val twinkle = 0.4f + 0.5f * sin(time * (0.8f + rand(i, 129)) + i * 2f)
            fill.color = withAlpha(-1, twinkle.coerceAtLeast(0.12f))
            canvas.drawCircle(rand(i, 131) * w, top + rand(i, 133) * 36f - 6f, 0.4f + 0.5f * rand(i, 135), fill)
        }
        val count = planets.size
        val gap = maxOf(w / count, 44f)
        var i = 0
        while (i * gap < w) {
            val kind = i % count
            val x = (i + 0.5f) * gap
            val len = 8f + 9f * rand(i, 137) + 22f * hollow(x / w)
            canvas.save()
            canvas.translate(x, top)
            canvas.rotate(sin(time * 0.5f + i * 1.8f) * 2.4f)
            thread(canvas, len, 0x73FFFFFF, 0.4f, top)
            val y = len + PLANET_RADII[kind]
            light(canvas, 0f, y, PLANET_RADII[kind] * 2.1f, PLANET_GLOWS[kind], 0.55f)
            if (kind == SATURN) sprites.stamp(canvas, ringBack, 0f, y, -17f)
            sprites.stamp(canvas, planets[kind], 0f, y)
            if (kind == SATURN) sprites.stamp(canvas, ringFront, 0f, y, -17f)
            canvas.restore()
            i++
        }
    }

    // ---- Stage lights ------------------------------------------------------------------------

    private val lamp by lazy {
        sprites.make("lamp", 16f, 22f, 8f, 4f) {
            stroke(0xFF3A3D45.toInt(), 1.2f) { moveTo(-5.4f, 1f); quadTo(-6.4f, 6f, -5.6f, 8f); moveTo(5.4f, 1f); quadTo(6.4f, 6f, 5.6f, 8f); moveTo(-5.4f, 1f); lineTo(5.4f, 1f) }
            shape(-5f, 0f, 5f, 0f, 0xFF16181D.toInt(), 0xFF5B606C.toInt(), 0xFF24272E.toInt(), 0xFF0D0E11.toInt()) {
                moveTo(-3f, 2.4f); lineTo(3f, 2.4f); lineTo(4.6f, 6f); lineTo(5f, 14f); lineTo(-5f, 14f); lineTo(-4.6f, 6f); close()
            }
            stroke(0x66000000, 0.5f) { for (k in 0..2) { moveTo(-3.8f, 5f + k * 1.7f); lineTo(3.8f, 5f + k * 1.7f) } }
            oval(0f, 14f, 5f, 1.5f, 0xFF0B0C0F.toInt())
        }
    }

    /** A white beam that widens and fades, which each lamp colours. */
    private val beam by lazy {
        sprites.make("beam", 76f, 100f, 38f, 0f) {
            fill.color = -0x1000000
            fill.shader = LinearGradient(0f, 0f, 0f, 100f, intArrayOf(0xB8FFFFFF.toInt(), 0x54FFFFFF, 0x1FFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.3f, 0.66f, 1f), Shader.TileMode.CLAMP)
            for (k in 0..5) {
                val s = 1f - k * 0.13f
                fill.alpha = 70
                canvas.drawPath(Path().apply { moveTo(-4f * s, 0f); lineTo(4f * s, 0f); lineTo(34f * s, 100f); lineTo(-34f * s, 100f); close() }, fill)
            }
            fill.alpha = 255
            fill.shader = null
        }
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun stageLights(canvas: Canvas, w: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        val colors = intArrayOf(accent, 0xFF35D6FF.toInt(), highlight, 0xFFB45CFF.toInt(), 0xFFFFB02E.toInt())
        val count = (w / 66f).toInt().coerceAtLeast(2)
        val gap = w / count
        for (i in 0 until count) {
            val x = (i + 0.5f) * gap
            val color = blend(colors[i % colors.size], -1, 0.12f)
            val swing = 26f * sin(time * 0.62f + i * 1.25f)
            val level = 0.7f + 0.3f * sin(time * 1.7f + i * 2.1f)
            canvas.save()
            canvas.translate(x, top + 4f)
            canvas.rotate(swing)
            if (filters.size > 24) filters.clear()
            beamPaint.colorFilter = filters.getOrPut(color) { android.graphics.PorterDuffColorFilter(color or -0x1000000, PorterDuff.Mode.SRC_IN) }
            beamPaint.alpha = (255 * level).toInt()
            canvas.save()
            canvas.translate(0f, 13f)
            canvas.drawBitmap(beam.bitmap, null, beam.box, beamPaint)
            canvas.restore()
            sprites.stamp(canvas, lamp, 0f, 0f)
            light(canvas, 0f, 14f, 13f, color, level)
            fill.color = withAlpha(blend(color, -1, 0.75f), 0.95f)
            box.set(-3.8f, 13f, 3.8f, 15.2f)
            canvas.drawOval(box, fill)
            canvas.restore()
        }
        truss(canvas, w, top - 1f)
    }

    /** The metal frame the lamps hang from. */
    private fun truss(canvas: Canvas, w: Float, y: Float) {
        line.strokeWidth = 0.9f
        line.color = 0xFF50545E.toInt()
        var x = -8f
        while (x < w + 8f) {
            canvas.drawLine(x, y - 3f, x + 8f, y + 4f, line)
            canvas.drawLine(x + 8f, y + 4f, x + 16f, y - 3f, line)
            x += 16f
        }
        for (dy in floatArrayOf(-3.4f, 4.4f)) {
            line.strokeWidth = 1.9f
            line.color = 0xFF2A2D34.toInt()
            canvas.drawLine(-2f, y + dy, w + 2f, y + dy, line)
            line.strokeWidth = 0.6f
            line.color = 0xFF8D93A1.toInt()
            canvas.drawLine(-2f, y + dy - 0.4f, w + 2f, y + dy - 0.4f, line)
        }
    }

    // ---- Records -----------------------------------------------------------------------------

    private val disc by lazy {
        sprites.make("record", 30f, 30f) {
            ball(0f, 0f, 14f, 0xFF25262B.toInt(), 0xFF101114.toInt(), 0xFF1C1D21.toInt())
            for (k in 0 until 8) stroke(if (k % 3 == 0) 0x40FFFFFF else 0x1FFFFFFF, 0.3f) { addCircle(0f, 0f, 6.2f + k * 0.98f, Path.Direction.CW) }
            stroke(0x4DFFFFFF, 0.5f) { addCircle(0f, 0f, 13.8f, Path.Direction.CW) }
        }
    }

    /** The light on the grooves, which stays in place while the record turns. */
    private val sheen by lazy {
        sprites.make("record-sheen", 30f, 30f) {
            canvas.clipPath(Path().apply { addCircle(0f, 0f, 13.6f, Path.Direction.CW); addCircle(0f, 0f, 5.6f, Path.Direction.CCW) })
            for (start in floatArrayOf(-62f, 118f)) for (k in 0..4) {
                shape(0x17FFFFFF) { moveTo(0f, 0f); arcTo(-15f, -15f, 15f, 15f, start + k * 3.4f, 34f - k * 6.8f, false); close() }
            }
        }
    }

    private fun label(index: Int, main: Int, second: Int): Sprite = sprites.make("record-label-$index", 11f, 11f) {
        dot(0f, 0f, 5f, main)
        shape(second) { addArc(-5f, -5f, 5f, 5f, 20f, 140f); close() }
        stroke(0x66000000, 0.4f) { addCircle(0f, 0f, 3.4f, Path.Direction.CW) }
        stroke(0xB3FFFFFF.toInt(), 0.5f) { moveTo(-2.6f, -2f); lineTo(1.4f, -2f); moveTo(-2f, -3.1f); lineTo(1f, -3.1f) }
        dot(0f, 0f, 0.8f, 0xFF0A0A0C.toInt())
    }

    private val labels by lazy {
        listOf(
            label(0, 0xFFE8433A.toInt(), 0xFFFFD166.toInt()), label(1, 0xFF20B2AA.toInt(), 0xFFF4F1DE.toInt()),
            label(2, 0xFFF4A259.toInt(), 0xFF5B3A29.toInt()), label(3, 0xFF7C5CFF.toInt(), 0xFFFF8AD8.toInt()),
        )
    }

    private fun cassette(name: String, shell: Int, sticker: Int): Sprite = sprites.make("cassette-$name", 32f, 22f, 16f, 1f) {
        shape(0f, 0f, 0f, 19f, blend(shell, -1, 0.28f), shell, darker(shell, 0.7f)) { addRoundRect(-14f, 0f, 14f, 18.6f, 1.8f, 1.8f, Path.Direction.CW) }
        shape(sticker) { addRoundRect(-11.6f, 2f, 11.6f, 13f, 1f, 1f, Path.Direction.CW) }
        shape(blend(sticker, shell, 0.55f)) { addRect(-11.6f, 9.2f, 11.6f, 11f, Path.Direction.CW) }
        stroke(0x99303030.toInt(), 0.45f) { moveTo(-10f, 4f); lineTo(9f, 4f); moveTo(-10f, 5.6f); lineTo(6f, 5.6f) }
        shape(0xFF17181C.toInt()) { addRoundRect(-7.6f, 6.4f, 7.6f, 11.4f, 2.4f, 2.4f, Path.Direction.CW) }
        shape(darker(shell, 0.55f)) { moveTo(-7.4f, 18.6f); lineTo(-6f, 14.8f); lineTo(6f, 14.8f); lineTo(7.4f, 18.6f); close() }
        for (x in floatArrayOf(-12.4f, 12.4f)) dot(x, 1.6f, 0.5f, 0x80000000.toInt())
    }

    private val cassettes by lazy {
        listOf(cassette("cream", 0xFFE9DFC7.toInt(), 0xFFFF8A5B.toInt()), cassette("ink", 0xFF3B4252.toInt(), 0xFFF2E9D8.toInt()))
    }

    fun records(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 41f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val x = (i + 0.45f) * gap
            val u = x / w
            canvas.save()
            canvas.translate(x, top)
            canvas.rotate(sin(time * 0.75f + i * 1.6f) * 3f)
            if (i % 3 == 1) {
                val len = 4f + 8f * rand(i, 139) + 22f * hollow(u)
                line.color = 0x99D9C7A5.toInt()
                line.strokeWidth = 0.5f
                thread(canvas, 0f, line.color, 0.5f, top)
                canvas.drawLine(0f, 0f, -6f, len + 1f, line)
                canvas.drawLine(0f, 0f, 6f, len + 1f, line)
                val size = 0.86f
                sprites.stamp(canvas, cassettes[i / 3 % 2], 0f, len, sx = size)
                for (side in intArrayOf(-1, 1)) reel(canvas, side * 4.8f * size, len + 8.9f * size, 1.9f * size, time * 2f)
            } else {
                val size = 0.66f + 0.18f * rand(i, 141) + 0.12f * hollow(u)
                val len = 3f + 7f * rand(i, 143) + 20f * hollow(u)
                thread(canvas, len + 2f, 0x99D9C7A5.toInt(), 0.5f, top)
                val y = len + 14f * size
                sprites.stamp(canvas, disc, 0f, y, 0f, size)
                sprites.stamp(canvas, labels[i % 4], 0f, y, time * 60f + i * 70f, size)
                sprites.stamp(canvas, sheen, 0f, y, 0f, size)
            }
            canvas.restore()
        }
    }

    private fun reel(canvas: Canvas, x: Float, y: Float, r: Float, turn: Float) {
        fill.color = 0xFFF1ECE0.toInt()
        canvas.drawCircle(x, y, r, fill)
        line.color = 0xFF17181C.toInt()
        line.strokeWidth = r * 0.42f
        for (k in 0..2) {
            val a = turn + k * 2.094f
            canvas.drawLine(x + cos(a) * r * 0.45f, y + sin(a) * r * 0.45f, x + cos(a) * r * 0.95f, y + sin(a) * r * 0.95f, line)
        }
    }

    // ---- Dreamcatchers -----------------------------------------------------------------------

    private fun hoop(name: String, wrap: Int, bead: Int): Sprite = sprites.make("hoop-$name", 28f, 28f) {
        val r = 11.6f
        // The web: loops between points on the hoop, each ring half a step further round.
        for (ring in 0..3) {
            val outer = r * floatArrayOf(1f, 0.7f, 0.47f, 0.28f)[ring]
            val inner = r * floatArrayOf(0.7f, 0.47f, 0.28f, 0.14f)[ring]
            stroke(0xCCF4EFE4.toInt(), 0.38f) {
                for (k in 0..9) {
                    val a = (k + 0.5f * (ring % 2)) * 2f * PI.toFloat() / 9f
                    val m = a + PI.toFloat() / 9f
                    val b = a + 2f * PI.toFloat() / 9f
                    if (k == 0) moveTo(cos(a) * outer, sin(a) * outer)
                    lineTo(cos(m) * inner, sin(m) * inner)
                    lineTo(cos(b) * outer, sin(b) * outer)
                }
            }
        }
        dot(0f, 0f, 1.5f, bead)
        dot(-0.45f, -0.45f, 0.45f, 0xCCFFFFFF.toInt())
        for (k in 0 until 4) { val a = k * 1.7f + 0.5f; dot(cos(a) * r * 0.58f, sin(a) * r * 0.58f, 0.75f, bead) }
        stroke(darker(wrap, 0.6f), 2.1f) { addCircle(0f, 0f, r, Path.Direction.CW) }
        stroke(wrap, 1.5f) { addCircle(0f, 0f, r, Path.Direction.CW) }
        stroke(darker(wrap, 0.7f), 0.35f) {
            for (k in 0 until 44) { val a = k * 2f * PI.toFloat() / 44f; moveTo(cos(a) * (r - 0.9f), sin(a) * (r - 0.9f)); lineTo(cos(a + 0.07f) * (r + 0.9f), sin(a + 0.07f) * (r + 0.9f)) }
        }
    }

    private fun feather(name: String, base: Int, tip: Int): Sprite = sprites.make("feather-$name", 8f, 22f, 4f, 1f) {
        shape(0f, 2f, 0f, 20f, base, tip) {
            moveTo(0f, 2f)
            cubicTo(4.4f, 5f, 3.6f, 14f, 0f, 20f)
            cubicTo(-3.6f, 14f, -4.4f, 5f, 0f, 2f)
        }
        stroke(withAlpha(darker(base, 0.55f), 0.4f), 0.3f) {
            for (k in 0..7) { val y = 4f + k * 1.9f; moveTo(0f, y); lineTo(2.7f, y + 2f); moveTo(0f, y); lineTo(-2.7f, y + 2f) }
        }
        stroke(0xE6FFFFFF.toInt(), 0.45f) { moveTo(0f, 0f); lineTo(0f, 18.6f) }
    }

    private val hoops by lazy {
        listOf(hoop("sand", 0xFFC89B6A.toInt(), 0xFF2EC4B6.toInt()), hoop("rose", 0xFFE0A3A0.toInt(), 0xFFFFC857.toInt()), hoop("night", 0xFF8A7BD8.toInt(), 0xFFFF9BD2.toInt()))
    }
    private val feathers by lazy {
        listOf(
            feather("teal", 0xFFF7F3EA.toInt(), 0xFF2EC4B6.toInt()), feather("rose", 0xFFFFF1EC.toInt(), 0xFFFF8FA3.toInt()),
            feather("violet", 0xFFF1EDFF.toInt(), 0xFF8A6BFF.toInt()),
        )
    }

    fun dreamcatchers(canvas: Canvas, w: Float, top: Float, time: Float) {
        val count = (w / 66f).toInt().coerceAtLeast(2)
        val gap = w / count
        for (i in 0 until count) {
            val x = (i + 0.5f) * gap
            val u = x / w
            val size = 0.54f + 0.1f * rand(i, 145) + 0.36f * hollow(u)
            val len = 9f * hollow(u) - 6f + 3f * rand(i, 147)
            val sway = sin(time * 0.7f + i * 1.7f)
            canvas.save()
            canvas.translate(x, top)
            canvas.rotate(sway * 3f)
            thread(canvas, len, 0xB3D8C3A5.toInt(), 0.7f, top)
            canvas.translate(0f, len + 11.6f * size)
            canvas.scale(size, size)
            for (k in -1..1) {
                // Feathers swing a little later than the hoop they hang from.
                val lag = sin(time * 0.7f + i * 1.7f - 0.7f + k * 0.4f)
                val fx = k * 7.4f
                val fy = 11.6f * cos(k * 0.69f)
                canvas.save()
                canvas.translate(fx, fy)
                canvas.rotate(lag * 7f - k * 5f)
                thread(canvas, if (k == 0) 7f else 4f, 0xCCD8C3A5.toInt(), 0.6f)
                val down = if (k == 0) 7f else 4f
                sprites.stamp(canvas, feathers[(i + k + 3) % 3], 0f, down, sx = if (k == 0) 0.95f else 0.78f)
                fill.color = if (i % 2 == 0) 0xFF2EC4B6.toInt() else 0xFFFFC857.toInt()
                canvas.drawCircle(0f, down - 0.6f, 1.05f, fill)
                canvas.restore()
            }
            sprites.stamp(canvas, hoops[i % 3], 0f, 0f, i * 25f)
            canvas.restore()
        }
    }

    private companion object {
        const val SATURN = 5
        val PLANET_RADII = floatArrayOf(3.6f, 5.4f, 6.2f, 4.8f, 9.6f, 7.4f, 6.4f)
        val PLANET_GLOWS = intArrayOf(
            0xFFCDBBA8.toInt(), 0xFFFFD27A.toInt(), 0xFF5FA8FF.toInt(), 0xFFFF8A5C.toInt(), 0xFFFFCE9A.toInt(), 0xFFFFE2A0.toInt(), 0xFF6F9DFF.toInt(),
        )
    }
}
