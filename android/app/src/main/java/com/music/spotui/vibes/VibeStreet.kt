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

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
 * Decorations found above streets and in windows: neon signs, open umbrellas on a wire, glass
 * globes with small gardens in them, and hot-air balloons between clouds. The canvas unit is one
 * dp, and the lowest pieces hang between the page's title and the buttons on its right.
 */
internal class VibeStreet(private val sprites: Sprites) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    private fun hollow(u: Float): Float = exp(-((u - 0.64f) / 0.13f).pow(2))

    // ---- Neon signs --------------------------------------------------------------------------

    /** A bent glass tube, switched off or [lit]. A lit one glows in its colour around a white core. */
    private fun tube(name: String, color: Int, lit: Boolean, build: Path.() -> Unit): Sprite = sprites.make("neon-$name-$lit", 44f, 44f) {
        if (!lit) {
            stroke(0xFF2B2E36.toInt(), 2.1f, build)
            stroke(blend(0xFF6B7080.toInt(), color, 0.35f), 1.1f, build)
            return@make
        }
        line.maskFilter = BlurMaskFilter(7f, BlurMaskFilter.Blur.NORMAL)
        stroke(withAlpha(color, 0.6f), 6f, build)
        line.maskFilter = BlurMaskFilter(2.4f, BlurMaskFilter.Blur.NORMAL)
        stroke(withAlpha(color, 0.95f), 3.2f, build)
        line.maskFilter = null
        stroke(blend(color, -1, 0.25f), 1.7f, build)
        stroke(0xF2FFFFFF.toInt(), 0.7f, build)
    }

    private class Sign(val off: Sprite, val on: Sprite, val hook: Float, val height: Float)

    private fun sign(name: String, color: Int, hook: Float, height: Float, build: Path.() -> Unit) =
        Sign(tube(name, color, false, build), tube(name, color, true, build), hook, height)

    private val signs by lazy {
        listOf(
            sign("heart", 0xFFFF3D81.toInt(), 5f, -6.4f) {
                moveTo(0f, 9f)
                cubicTo(-14f, 0f, -10f, -10.5f, -4.6f, -8f)
                cubicTo(-2f, -7f, 0f, -4f, 0f, -3f)
                cubicTo(0f, -4f, 2f, -7f, 4.6f, -8f)
                cubicTo(10f, -10.5f, 14f, 0f, 0f, 9f)
            },
            sign("note", 0xFF25D8FF.toInt(), 5f, -8f) {
                moveTo(-4f, 6f); lineTo(-4f, -7f); lineTo(7f, -9f); lineTo(7f, 4f)
                moveTo(-4f, -3f); lineTo(7f, -5f)
                addOval(-9f, 3.6f, -3.8f, 8.4f, Path.Direction.CW)
                addOval(2f, 1.6f, 7.2f, 6.4f, Path.Direction.CW)
            },
            sign("bolt", 0xFFFFD21F.toInt(), 2.4f, -9.6f) {
                moveTo(2.4f, -10f); lineTo(-6f, 1.6f); lineTo(-0.6f, 1.6f); lineTo(-2.6f, 10f); lineTo(6f, -2.4f); lineTo(0.6f, -2.4f); close()
            },
            sign("moon", 0xFFA55CFF.toInt(), 1f, -9f) {
                moveTo(2f, -9f)
                cubicTo(-9f, -9f, -11f, 6f, -1f, 8.8f)
                cubicTo(3f, 9.8f, 7f, 8f, 8.6f, 4.4f)
                cubicTo(0f, 6f, -3f, -3f, 2f, -9f)
                moveTo(6.4f, -5.4f); lineTo(6.4f, -1.4f); moveTo(4.4f, -3.4f); lineTo(8.4f, -3.4f)
            },
            sign("star", 0xFFFF7A2F.toInt(), 0f, -10f) {
                for (k in 0..10) {
                    val r = if (k % 2 == 0) 10f else 4.3f
                    val a = k * PI.toFloat() / 5f
                    if (k == 0) moveTo(0f, -r) else lineTo(sin(a) * r, -cos(a) * r)
                }
                close()
            },
            sign("phones", 0xFF3DFF9A.toInt(), 4f, -7.4f) {
                moveTo(-8f, 4f); lineTo(-8f, 0f); cubicTo(-8f, -11f, 8f, -11f, 8f, 0f); lineTo(8f, 4f)
                addRoundRect(-9.6f, 1.6f, -5.4f, 8.4f, 1.8f, 1.8f, Path.Direction.CW)
                addRoundRect(5.4f, 1.6f, 9.6f, 8.4f, 1.8f, 1.8f, Path.Direction.CW)
            },
        )
    }

    fun neon(canvas: Canvas, w: Float, top: Float, time: Float) {
        val count = (w / 54f).toInt().coerceAtLeast(2)
        val gap = w / count
        for (i in 0 until count) {
            val x = (i + 0.5f) * gap
            val s = signs[i % signs.size]
            val size = 0.78f + 0.1f * rand(i, 211) + 0.24f * hollow(x / w)
            val y = top + 10f + 5f * rand(i, 213) + 15f * hollow(x / w)
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(1.4f * sin(time * 0.5f + i * 1.9f))
            line.color = 0x8CB9BECC.toInt()
            line.strokeWidth = 0.45f
            for (side in intArrayOf(-1, 1)) if (s.hook > 0f || side > 0) canvas.drawLine(side * s.hook * size, -y - 4f, side * s.hook * size, s.height * size, line)
            sprites.stamp(canvas, s.off, 0f, 0f, sx = size)
            sprites.stamp(canvas, s.on, 0f, 0f, sx = size, alpha = level(time, i))
            canvas.restore()
        }
    }

    /** How bright sign [i] is: steady with a faint hum, and now and then a short stutter. */
    private fun level(time: Float, i: Int): Float {
        val round = (time / 5.3f + i * 0.37f)
        val at = (round - round.toInt()) * 5.3f
        val stutters = rand(round.toInt() + i * 13, 215) > 0.62f
        if (stutters && at < 0.5f) return if ((at * 14f).toInt() % 2 == 0) 0.25f else 0.95f
        return 0.94f + 0.06f * sin(time * 11f + i)
    }

    // ---- Umbrellas ---------------------------------------------------------------------------

    private fun umbrella(index: Int, color: Int): Sprite = sprites.make("umbrella-$index", 36f, 34f, 18f, 2f) {
        stroke(0xFFB9BECB.toInt(), 0.8f) { moveTo(0f, 0f); lineTo(0f, 25f) }
        stroke(0xFF7A4A2A.toInt(), 1.5f) { moveTo(0f, 24f); lineTo(0f, 27.4f); cubicTo(0f, 30.6f, 4.6f, 30.6f, 4.4f, 27f) }
        val ribs = floatArrayOf(-15.5f, -10.6f, -3.9f, 3.9f, 10.6f, 15.5f)
        // The inside of the far edge, seen under the canopy.
        shape(darker(color, 0.42f)) { moveTo(-15.5f, 14.6f); quadTo(0f, 9.4f, 15.5f, 14.6f); quadTo(0f, 17.4f, -15.5f, 14.6f) }
        for (k in 0 until 5) {
            val a = ribs[k]
            val b = ribs[k + 1]
            val light = floatArrayOf(0.34f, 0.2f, 0.06f, 0f, 0f)[k]
            val dark = floatArrayOf(1f, 1f, 0.96f, 0.84f, 0.7f)[k]
            val tone = darker(blend(if (k % 2 == 0) color else blend(color, -1, 0.42f), -1, light), dark)
            shape(0f, 1.6f, 0f, 16f, blend(tone, -1, 0.12f), darker(tone, 0.86f)) {
                moveTo(0f, 1.6f)
                quadTo(a * 1.04f, 3.4f, a, 14.6f)
                quadTo((a + b) / 2, 12.2f, b, 14.6f)
                quadTo(b * 1.04f, 3.4f, 0f, 1.6f)
            }
        }
        stroke(0x4D000000, 0.3f) { for (r in ribs) { moveTo(0f, 1.6f); quadTo(r * 1.04f, 3.4f, r, 14.6f) } }
        stroke(0x99FFFFFF.toInt(), 0.5f) { moveTo(-13f, 8f); quadTo(-10.6f, 4.4f, -5f, 3f) }
        dot(0f, 1.2f, 0.9f, 0xFFE3E6EE.toInt())
    }

    private val umbrellas by lazy {
        intArrayOf(0xFFFF4B5C.toInt(), 0xFFFFC02E.toInt(), 0xFF2FA8FF.toInt(), 0xFF35C98A.toInt(), 0xFFFF7BC0.toInt(), 0xFF8E63FF.toInt(), 0xFFFF8A34.toInt())
            .mapIndexed { i, c -> umbrella(i, c) }
    }

    fun umbrellas(canvas: Canvas, w: Float, top: Float, time: Float) {
        val swags = (w / 150f).toInt().coerceAtLeast(1)
        val span = w / swags
        fun wire(x: Float): Float {
            val u = (x / span).let { it - kotlin.math.floor(it) }
            val m = 2f * u - 1f
            return top - 9f + 7f * (1f - m * m)
        }
        path.reset()
        path.moveTo(-2f, wire(-2f))
        var x = -2f
        while (x < w + 4f) { x += 5f; path.lineTo(x, wire(x)) }
        line.color = 0x99A6ACBA.toInt()
        line.strokeWidth = 0.7f
        canvas.drawPath(path, line)
        val gap = 34f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val at = (i + 0.5f) * gap + (rand(i, 217) - 0.5f) * 5f
            val low = 13f * hollow(at / w)
            val y = wire(at)
            line.strokeWidth = 0.45f
            canvas.drawLine(at, y, at, y + 2f + low, line)
            sprites.stamp(
                canvas, umbrellas[(i * 3) % umbrellas.size], at, y + 1.5f + low,
                (if (i % 2 == 0) 9f else -10f) + 5f * sin(time * 0.75f + i * 1.6f), 0.72f + 0.12f * rand(i, 219) + 0.2f * hollow(at / w),
            )
        }
    }

    // ---- Glass gardens -----------------------------------------------------------------------

    private fun globe(name: String, plant: Brush.() -> Unit): Sprite = sprites.make("globe-$name", 32f, 38f, 16f, 1f) {
        val cy = 20f
        val r = 13f
        stroke(0xFFD8B26A.toInt(), 0.9f) { addCircle(0f, 3.4f, 1.8f, Path.Direction.CW) }
        shape(-2.6f, 5f, 2.6f, 5f, 0xFFF3D48E.toInt(), 0xFF9C7430.toInt()) { addRoundRect(-2.6f, 5f, 2.6f, 7.6f, 0.8f, 0.8f, Path.Direction.CW) }
        ball(0f, cy, r, 0x14FFFFFF, 0x1FDDF3FF, 0x52DDF3FF, reach = 1.02f)
        canvas.save()
        canvas.clipPath(Path().apply { addCircle(0f, cy, r - 0.6f, Path.Direction.CW) })
        // Sand and pebbles, dark soil, then moss.
        shape(0xFFCDB48A.toInt()) { addRect(-r, cy + 9.4f, r, cy + r, Path.Direction.CW) }
        for (k in 0 until 16) dot(-9f + k * 1.2f, cy + 10.4f + 1.4f * rand(k, 221), 0.7f + 0.4f * rand(k, 223), blend(0xFF8C8478.toInt(), 0xFFF0E8DA.toInt(), rand(k, 225)))
        shape(0f, cy + 5f, 0f, cy + 10f, 0xFF4A3322.toInt(), 0xFF2B1C12.toInt()) { moveTo(-r, cy + 6.4f); quadTo(-4f, cy + 4.6f, 2f, cy + 6f); quadTo(8f, cy + 7f, r, cy + 5.6f); lineTo(r, cy + 9.8f); lineTo(-r, cy + 9.8f); close() }
        for (k in 0 until 26) {
            val x = -11.5f + k * 0.92f
            val tone = blend(0xFF2F6B2F.toInt(), 0xFF9BCB4E.toInt(), rand(k, 227))
            dot(x, cy + 6f + 1.1f * rand(k, 229), 1.2f + 0.7f * rand(k, 231), tone)
        }
        plant()
        canvas.restore()
        // Light on the glass.
        stroke(0x8CFFFFFF.toInt(), 0.5f) { addCircle(0f, cy, r, Path.Direction.CW) }
        stroke(0xB3FFFFFF.toInt(), 1.3f) { addArc(-r + 2.4f, cy - r + 2.4f, r - 2.4f, cy + r - 2.4f, 196f, 46f) }
        stroke(0x59FFFFFF, 0.8f) { addArc(-r + 2.2f, cy - r + 2.2f, r - 2.2f, cy + r - 2.2f, 18f, 38f) }
        dot(6.4f, cy - 7.4f, 0.9f, 0xB3FFFFFF.toInt())
    }

    /** A rosette of thick leaves, the way a succulent grows. */
    private fun Brush.rosette(x: Float, y: Float, size: Float, dark: Int, light: Int, tip: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size * 0.8f)
        for (ring in 0..2) for (k in 0 until 8 - ring * 2) turned(k * 360f / (8 - ring * 2) + ring * 24f) {
            val len = 5.6f - ring * 1.6f
            shape(0f, 0f, 0f, -len, dark, light, tip) { moveTo(0f, 0f); cubicTo(-2.1f, -len * 0.4f, -1.5f, -len * 0.86f, 0f, -len); cubicTo(1.5f, -len * 0.86f, 2.1f, -len * 0.4f, 0f, 0f) }
        }
        canvas.restore()
    }

    private val globes by lazy {
        val floor = 25f
        listOf(
            globe("succulent") {
                rosette(-4.4f, floor - 0.6f, 1.05f, 0xFF3C7A5E.toInt(), 0xFF8FD0A8.toInt(), 0xFFFF9FB2.toInt())
                rosette(4.8f, floor + 0.2f, 0.86f, 0xFF6A4B8A.toInt(), 0xFFC3A2E6.toInt(), 0xFFFFD3F0.toInt())
            },
            globe("cactus") {
                for ((x, y, rx, ry) in listOf(floatArrayOf(-2.6f, floor - 4.6f, 2.7f, 6.4f), floatArrayOf(-6f, floor - 3.4f, 1.2f, 2.6f), floatArrayOf(5f, floor - 1.4f, 3f, 3.2f))) {
                    egg(x, y, rx, ry, 0xFF8ED37B.toInt(), 0xFF3E9355.toInt(), 0xFF1C5736.toInt(), ox = -rx * 0.4f, oy = -ry * 0.3f)
                    stroke(0x66E8FFD8, 0.3f) { for (d in -1..1) { moveTo(x + d * rx * 0.45f, y - ry * 0.8f); lineTo(x + d * rx * 0.5f, y + ry * 0.8f) } }
                }
                for (k in 0 until 5) { val a = k * 1.2566f; dot(-2.6f + cos(a) * 1.3f, floor - 11f + sin(a) * 1f, 0.9f, 0xFFFF6FA5.toInt()) }
                dot(-2.6f, floor - 11f, 0.7f, 0xFFFFE27A.toInt())
            },
            globe("mushroom") {
                for (side in intArrayOf(-1, 1)) for (k in 0..3) stroke(blend(0xFF3B8C46.toInt(), 0xFFA6DB6A.toInt(), k / 3f), 0.7f) { moveTo(side * 5f, floor + 1f); quadTo(side * (5f + k * 1.1f), floor - 6f - k, side * (6f + k * 1.9f), floor - 4f - k * 0.8f) }
                for ((x, h, cap) in listOf(Triple(-2f, 6.4f, 4f), Triple(3f, 3.8f, 2.8f))) {
                    shape(x - 1f, 0f, x + 1f, 0f, 0xFFFFF6E4.toInt(), 0xFFD9C6A2.toInt()) { addRoundRect(x - 0.95f, floor - h, x + 0.95f, floor + 1.4f, 0.8f, 0.8f, Path.Direction.CW) }
                    shape(0f, floor - h - cap, 0f, floor - h + 0.6f, 0xFFFF6B5A.toInt(), 0xFFB5161F.toInt()) { moveTo(x - cap, floor - h + 0.6f); cubicTo(x - cap, floor - h - cap * 1.1f, x + cap, floor - h - cap * 1.1f, x + cap, floor - h + 0.6f); quadTo(x, floor - h - 0.5f, x - cap, floor - h + 0.6f) }
                    dot(x - cap * 0.35f, floor - h - cap * 0.36f, cap * 0.15f, -1)
                    dot(x + cap * 0.3f, floor - h - cap * 0.22f, cap * 0.12f, -1)
                    dot(x + cap * 0.02f, floor - h - cap * 0.62f, cap * 0.1f, -1)
                }
            },
        )
    }
    private val halo by lazy {
        sprites.make("globe-halo", 48f, 48f) { ball(0f, 0f, 24f, 0x52E9FFC9, 0x26C9F5B0, 0x00C9F5B0) }
    }

    fun glassGardens(canvas: Canvas, w: Float, top: Float, time: Float) {
        val count = (w / 47f).toInt().coerceAtLeast(2)
        val gap = w / count
        for (i in 0 until count) {
            val x = (i + 0.5f) * gap
            val u = x / w
            val size = 0.6f + 0.14f * rand(i, 233) + 0.26f * hollow(u)
            val len = 0.5f + 3f * rand(i, 235) + 7f * hollow(u)
            canvas.save()
            canvas.translate(x, top - 6f)
            canvas.rotate(2.6f * sin(time * 0.62f + i * 1.7f))
            line.color = 0xA6D8B26A.toInt()
            line.strokeWidth = 0.55f
            canvas.drawLine(0f, -top, 0f, len + 1f, line)
            sprites.stamp(canvas, halo, 0f, len + 21f * size, sx = size, alpha = 0.75f + 0.25f * sin(time * 0.9f + i * 2f))
            sprites.stamp(canvas, globes[(i * 2 + 1) % 3], 0f, len, sx = size)
            // A small light wanders inside the glass.
            val a = time * 0.7f + i * 2.4f
            val fx = 6f * size * cos(a)
            val fy = len + (17f + 4f * sin(a * 1.6f)) * size
            fill.color = withAlpha(0xFFFFE98A.toInt(), 0.35f + 0.3f * sin(time * 2.3f + i))
            canvas.drawCircle(fx, fy, 2f * size, fill)
            fill.color = 0xF2FFF9D8.toInt()
            canvas.drawCircle(fx, fy, 0.7f * size, fill)
            canvas.restore()
        }
    }

    // ---- Hot-air balloons --------------------------------------------------------------------

    private fun balloon(index: Int, first: Int, second: Int): Sprite = sprites.make("balloon-$index", 34f, 48f, 17f, 20f) {
        fun Path.envelope() {
            moveTo(0f, -18f)
            cubicTo(20f, -18f, 19f, 3f, 4f, 15f)
            lineTo(-4f, 15f)
            cubicTo(-19f, 3f, -20f, -18f, 0f, -18f)
        }
        canvas.save()
        canvas.clipPath(Path().apply { envelope() })
        // The coloured cloths of the balloon narrow towards both sides, as they do on a round shape.
        dot(0f, -3f, 24f, first)
        for ((k, rx) in floatArrayOf(12.4f, 8.2f, 3.4f).withIndex()) oval(0f, -2f, rx, 21f, if (k % 2 == 0) second else first)
        shape(withAlpha(-1, 0.85f)) { addRect(-20f, -4.6f, 20f, -2f, Path.Direction.CW) }
        shape(withAlpha(darker(first, 0.7f), 0.85f)) { addRect(-20f, -2f, 20f, -0.9f, Path.Direction.CW) }
        ball(0f, -3f, 24f, 0x80FFFFFF.toInt(), 0x1AFFFFFF, 0x26000000, 0x8C000018.toInt(), ox = -7f, oy = -9f, reach = 1.15f)
        canvas.restore()
        stroke(0xFFC9A273.toInt(), 0.4f) { moveTo(-3.6f, 15f); lineTo(-2.6f, 21f); moveTo(3.6f, 15f); lineTo(2.6f, 21f); moveTo(0f, 15f); lineTo(0f, 21f) }
        shape(0f, 21f, 0f, 26f, 0xFFB57A42.toInt(), 0xFF6E431F.toInt()) { addRoundRect(-3.2f, 21f, 3.2f, 26f, 1f, 1f, Path.Direction.CW) }
        stroke(0x80402008.toInt(), 0.3f) { for (k in 1..2) { moveTo(-3f, 21f + k * 1.7f); lineTo(3f, 21f + k * 1.7f) } }
        stroke(0xFFE8C08A.toInt(), 0.6f) { moveTo(-3.3f, 21f); lineTo(3.3f, 21f) }
    }

    private val balloons by lazy {
        listOf(
            balloon(0, 0xFFE8433A.toInt(), 0xFFFFD35C.toInt()), balloon(1, 0xFF2D7FF0.toInt(), 0xFFF4F7FF.toInt()),
            balloon(2, 0xFFFF7AB2.toInt(), 0xFF8F5BFF.toInt()), balloon(3, 0xFF1FAE8E.toInt(), 0xFFFFE9A6.toInt()),
            balloon(4, 0xFFFF8A2B.toInt(), 0xFF7A2BD0.toInt()),
        )
    }
    private val cloud by lazy {
        sprites.make("puff", 56f, 24f) {
            for ((x, y, r) in listOf(Triple(-14f, 3f, 8f), Triple(-4f, -2f, 9.6f), Triple(8f, 0f, 9f), Triple(17f, 4f, 6.6f), Triple(2f, 5f, 8f))) {
                ball(x, y, r, 0xE6FFFFFF.toInt(), 0xB3F2F6FF.toInt(), 0x00E6EEFF)
            }
        }
    }

    fun hotAirBalloons(canvas: Canvas, w: Float, top: Float, time: Float) {
        val clouds = (w / 62f).toInt() + 1
        for (i in 0..clouds) {
            val x = i * 62f + 9f * sin(time * 0.11f + i * 2f)
            sprites.stamp(canvas, cloud, x, top - 2f + 9f * rand(i, 237) + 14f * hollow(x / w), sx = 0.62f + 0.36f * rand(i, 239), alpha = 0.72f)
        }
        val gap = 49f
        val n = (w / gap).toInt()
        for (i in 0..n) {
            val x = (i + 0.5f) * gap + (rand(i, 241) - 0.5f) * 10f
            val near = hollow(x / w)
            val size = 0.42f + 0.16f * rand(i, 243) + 0.5f * near
            val y = top - 1f + 6f * rand(i, 245) + 10f * near + 2.2f * sin(time * 0.5f + i * 1.9f)
            canvas.save()
            canvas.translate(x + 2.5f * sin(time * 0.23f + i * 1.3f), y)
            canvas.rotate(2f * sin(time * 0.45f + i))
            // The burner lights up for a moment now and then.
            val burn = sin(time * 0.9f + i * 2.6f).coerceAtLeast(0f).pow(6) * (0.8f + 0.2f * sin(time * 23f))
            if (burn > 0.03f) {
                fill.color = withAlpha(0xFFFFB43C.toInt(), burn)
                canvas.drawOval(-1.5f * size, 14f * size, 1.5f * size, 21f * size, fill)
                fill.color = withAlpha(0xFFFFF3C0.toInt(), burn)
                canvas.drawOval(-0.7f * size, 16f * size, 0.7f * size, 21f * size, fill)
            }
            sprites.stamp(canvas, balloons[(i * 2 + 1) % balloons.size], 0f, 0f, sx = size)
            canvas.restore()
        }
    }
}
