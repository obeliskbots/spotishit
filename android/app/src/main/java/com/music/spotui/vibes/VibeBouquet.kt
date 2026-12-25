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
import android.graphics.Paint
import android.graphics.Path
import com.music.spotui.vibes.VibeDecor.Companion.blend
import com.music.spotui.vibes.VibeDecor.Companion.darker
import com.music.spotui.vibes.VibeDecor.Companion.rand
import com.music.spotui.vibes.VibeDecor.Companion.withAlpha
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * More plants that hang along the top of the screen: weeping cherry, sunflowers, orchids, maple
 * and an evergreen garland with holly. They share the vine, the leaves and the lower-hanging part
 * between the title and the buttons with [garden]. The canvas unit is one dp.
 */
internal class VibeBouquet(private val sprites: Sprites, private val garden: VibeGarden) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    // ---- Weeping cherry ----------------------------------------------------------------------

    private fun cherry(name: String, edge: Int, mid: Int, core: Int): Sprite = sprites.make("cherry-$name", 18f, 18f) {
        for (k in 0 until 5) turned(k * 72f) {
            dot(0.4f, -4.4f, 3.7f, 0x1F000000)
            shape(0f, -0.6f, 0f, -7.8f, core, mid, edge) {
                moveTo(0f, 0f)
                cubicTo(-2.8f, -1.6f, -5.3f, -4.8f, -3.1f, -7.4f)
                quadTo(-1.4f, -8.4f, 0f, -6.7f)
                quadTo(1.4f, -8.4f, 3.1f, -7.4f)
                cubicTo(5.3f, -4.8f, 2.8f, -1.6f, 0f, 0f)
            }
            stroke(withAlpha(core, 0.45f), 0.25f) {
                moveTo(0f, -1.4f); lineTo(0f, -5.6f)
                moveTo(-0.5f, -1.6f); lineTo(-1.6f, -5.4f)
                moveTo(0.5f, -1.6f); lineTo(1.6f, -5.4f)
            }
        }
        ball(0f, 0f, 2.3f, core, withAlpha(core, 0.5f), withAlpha(core, 0f))
        for (k in 0 until 11) turned(k * 32.7f + 8f) {
            val r = 2f + 1.3f * rand(k, 151)
            stroke(0xD9FFE9F1.toInt(), 0.28f) { moveTo(0f, 0f); lineTo(0f, -r) }
            dot(0f, -r, 0.4f, 0xFFFFCF55.toInt())
        }
    }

    private val cherries by lazy {
        listOf(
            cherry("pale", 0xFFFFFFFF.toInt(), 0xFFFFE3EE.toInt(), 0xFFF58BB4.toInt()),
            cherry("pink", 0xFFFFE8F1.toInt(), 0xFFFFB3D0.toInt(), 0xFFE0598F.toInt()),
        )
    }
    private val cherryBud by lazy {
        sprites.make("cherry-bud", 7f, 9f, 3.5f, 1f) {
            egg(0f, 4.6f, 2.1f, 2.9f, 0xFFFFC3DA.toInt(), 0xFFF07FAC.toInt(), 0xFFC94C84.toInt(), ox = -0.7f, oy = -1f, reach = 1.2f)
            shape(0xFF7C3B4B.toInt()) { moveTo(-1.2f, 1f); quadTo(-1.8f, 3f, -0.8f, 3.6f); lineTo(0f, 2.8f); lineTo(0.8f, 3.6f); quadTo(1.8f, 3f, 1.2f, 1f); close() }
        }
    }

    fun weepingCherry(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 15.5f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.3f) * gap + (rand(i, 153) - 0.5f) * 8f
            val y = garden.vineY(x, top)
            val len = 9f + 12f * rand(i, 155) + 36f * garden.hollow(x / w) * (0.55f + 0.45f * rand(i, 157))
            val step = 5.4f
            val count = (len / step).toInt().coerceAtLeast(1)
            path.reset()
            path.moveTo(x, y)
            for (k in 1..count) path.lineTo(whipX(x, k, i, time), y + k * step)
            line.color = 0xFF7A4A45.toInt()
            line.strokeWidth = 0.6f
            canvas.drawPath(path, line)
            sprites.stamp(canvas, cherryBud, whipX(x, count, i, time), y + count * step - 0.6f, 5f * sin(time + i), 0.72f)
            for (k in count - 1 downTo 1) {
                val side = if ((k + i) % 2 == 0) 1.5f else -1.5f
                val size = 0.6f - 0.26f * k / count + 0.08f * rand(k, 159 + i)
                sprites.stamp(canvas, cherries[(k + i) % 2], whipX(x, k, i, time) + side, y + k * step, i * 37f + k * 50f + 5f * sin(time * 0.8f + k), size)
            }
        }
        garden.vine(canvas, w, top, 0xFF6B4A42.toInt(), 3f)
        // The blossoms sit close together on the branch itself.
        val flowers = (w / 10.5f).toInt() + 1
        for (i in 0..flowers) {
            val x = i * 10.5f + 5f * (rand(i, 161) - 0.5f)
            val y = garden.vineY(x, top) - 1.5f + 5f * (rand(i, 163) - 0.4f)
            if (i % 5 == 3) sprites.stamp(canvas, cherryBud, x + 4f, y + 1f, 34f * (rand(i, 165) - 0.5f), 0.8f)
            sprites.stamp(canvas, cherries[(i * 2 + i / 3) % 2], x, y, i * 53f + 3f * sin(time * 0.6f + i), 0.58f + 0.3f * rand(i, 167))
        }
    }

    /** The place of joint [k] of a hanging twig, which bends more towards its end. */
    private fun whipX(x: Float, k: Int, i: Int, time: Float): Float =
        x + 0.5f * k * sin(time * 0.75f + i * 0.7f - k * 0.3f) + 0.9f * sin(k * 0.8f + i)

    // ---- Sunflowers --------------------------------------------------------------------------

    private val sunflower by lazy {
        sprites.make("sunflower", 36f, 36f) {
            for (layer in 0..1) {
                val dark = layer == 0
                for (k in 0 until 18) turned(k * 20f + if (dark) 10f else 0f) {
                    val len = (if (dark) 16.4f else 14.6f) + 1.2f * rand(k, 171 + layer)
                    shape(0f, -5f, 0f, -len, if (dark) 0xFFB85A00.toInt() else 0xFFE88A00.toInt(), if (dark) 0xFFF09A0C.toInt() else 0xFFFFC21C.toInt(), if (dark) 0xFFFFB92B.toInt() else 0xFFFFE663.toInt()) {
                        moveTo(-1.5f, -5f)
                        cubicTo(-2.9f, -8f, -2.3f, -len * 0.78f, 0f, -len)
                        cubicTo(2.3f, -len * 0.78f, 2.9f, -8f, 1.5f, -5f)
                        close()
                    }
                    stroke(0x40A34E00, 0.28f) { moveTo(0f, -6f); lineTo(0f, -len * 0.86f) }
                }
            }
            dot(0.3f, 0.5f, 7f, 0x40000000)
            ball(0f, 0f, 6.6f, 0xFF6E5A1E.toInt(), 0xFF3B2210.toInt(), 0xFF4A2A10.toInt(), 0xFF8A4F12.toInt())
            // Seeds in the spiral of a real flower head.
            for (k in 0 until 130) {
                val a = k * 2.39996f
                val r = 0.56f * sqrt(k.toFloat())
                val v = r / 6.4f
                val tone = when { v < 0.32f -> 0xFF9AA23A.toInt(); v < 0.72f -> 0xFF7A4A1C.toInt(); else -> 0xFFE9A02A.toInt() }
                dot(cos(a) * r, sin(a) * r, 0.24f + 0.12f * v, tone)
            }
        }
    }
    private val sunLeaf by lazy { garden.leaf("sun", 15f, 18f, 0xFF285C2B.toInt(), 0xFF76B04A.toInt()) }

    fun sunflowers(canvas: Canvas, w: Float, top: Float, time: Float) {
        garden.vine(canvas, w, top, 0xFF5F8A3C.toInt(), 2.2f)
        val leaves = (w / 12f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 12f
            val turn = 130f * (rand(i, 173) - 0.5f) + 2.5f * sin(time * 0.7f + i)
            sprites.stamp(canvas, sunLeaf, x, garden.vineY(x, top) - 2f, turn, 0.6f + 0.3f * rand(i, 175))
        }
        val gap = 37f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.45f) * gap + (rand(i, 177) - 0.5f) * 7f
            val u = x / w
            val low = 26f * garden.hollow(u) * (if (i % 2 == 0) 1f else 0.45f)
            val y = garden.vineY(x, top)
            val sway = sin(time * 0.7f + i * 1.8f)
            val fx = x + sway * (0.6f + low * 0.06f)
            if (low > 3f) {
                line.color = 0xFF5F8A3C.toInt()
                line.strokeWidth = 1.5f
                path.reset()
                path.moveTo(x, y)
                path.quadTo(x + 3f, y + low * 0.5f, fx, y + low)
                canvas.drawPath(path, line)
                sprites.stamp(canvas, sunLeaf, x + 1.6f, y + low * 0.42f, -58f + 4f * sway, 0.55f)
                sprites.stamp(canvas, sunLeaf, x + 1.6f, y + low * 0.55f, 60f + 4f * sway, 0.5f)
            }
            sprites.stamp(canvas, sunflower, fx, y + 2.5f + low, i * 29f + 4f * sway, 0.56f + 0.2f * rand(i, 179) + 0.16f * garden.hollow(u))
        }
    }

    // ---- Orchids -----------------------------------------------------------------------------

    private fun orchid(name: String, core: Int, main: Int, rim: Int, lip: Int): Sprite = sprites.make("orchid-$name", 30f, 28f) {
        // Three narrow sepals behind two broad petals, and the lip in front.
        for (a in floatArrayOf(0f, 122f, -122f)) turned(a) {
            egg(0f, -7f, 3.5f, 5.6f, core, main, rim, oy = 4f, reach = 1.6f)
            stroke(withAlpha(lip, 0.22f), 0.25f) { moveTo(0f, -2f); lineTo(0f, -11.6f); moveTo(0.8f, -3f); quadTo(1.7f, -7f, 1.3f, -10.6f); moveTo(-0.8f, -3f); quadTo(-1.7f, -7f, -1.3f, -10.6f) }
        }
        for (side in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.scale(side.toFloat(), 1f)
            egg(6.6f, -1.4f, 6.6f, 6f, core, core, main, rim, ox = -5f, oy = 1f, reach = 1.75f)
            stroke(withAlpha(lip, 0.26f), 0.28f) {
                for (d in -3..3) { moveTo(1.4f, -0.2f); quadTo(6f, -0.8f + d * 1f, 11.4f - abs(d) * 0.7f, -1.4f + d * 1.45f) }
            }
            canvas.restore()
        }
        for (side in intArrayOf(-1, 1)) turned(side * 38f) { egg(0f, 3.4f, 1.8f, 2.8f, blend(lip, -1, 0.25f), lip, darker(lip, 0.65f), oy = -2f, reach = 1.4f) }
        shape(0f, 1f, 0f, 9f, lip, darker(lip, 0.7f)) { moveTo(-1.5f, 1.6f); cubicTo(-3.4f, 5f, -2f, 7.4f, 0f, 9f); cubicTo(2f, 7.4f, 3.4f, 5f, 1.5f, 1.6f); close() }
        dot(0f, 2.4f, 1.3f, 0xFFFFD24A.toInt())
        for (k in -1..1) dot(k * 0.8f, 3.2f, 0.28f, 0xFFB4232E.toInt())
        egg(0f, 0f, 1.4f, 1.9f, 0xFFFFFFFF.toInt(), 0xFFFBE8F4.toInt(), blend(lip, -1, 0.5f))
    }

    private val orchids by lazy {
        listOf(
            orchid("white", 0xFFFFF4FA.toInt(), 0xFFFFFFFF.toInt(), 0xFFE9DDF0.toInt(), 0xFFD02A86.toInt()),
            orchid("magenta", 0xFFFFD9F0.toInt(), 0xFFE86BC0.toInt(), 0xFFB93A95.toInt(), 0xFF7A1262.toInt()),
            orchid("sunset", 0xFFFFF1C9.toInt(), 0xFFFFC48A.toInt(), 0xFFF08A6A.toInt(), 0xFFC02A4E.toInt()),
        )
    }
    private val orchidBud by lazy {
        sprites.make("orchid-bud", 8f, 10f, 4f, 1f) { egg(0f, 4.8f, 2.6f, 3.6f, 0xFFF3F6D6.toInt(), 0xFFC7D79A.toInt(), 0xFF7F9A55.toInt(), ox = -0.8f, oy = -1f, reach = 1.2f) }
    }

    fun orchids(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 53f
        val n = (w / gap).toInt() + 1
        for (i in -1..n) {
            // Each stem comes from above the edge, arches over and droops under its flowers.
            val x = (i + 0.1f) * gap
            val tip = (x + 47f) / w
            val drop = 11f + 5f * rand(i + 1, 181) + 27f * garden.hollow(tip)
            canvas.save()
            canvas.translate(x, top - 16f)
            canvas.rotate(1.8f * sin(time * 0.6f + i * 1.5f))
            val ex = 46f
            val ey = 16f + drop
            // The stem leaves the edge of the screen steeply and bends over by its own weight.
            val sx = -4f
            val sy = -top - 4f + 16f
            val cx = ex * 0.7f
            val cy = 2f
            path.reset()
            path.moveTo(sx, sy)
            path.quadTo(cx, cy, ex, ey)
            line.color = 0xFF4E6B35.toInt()
            line.strokeWidth = 1.5f
            canvas.drawPath(path, line)
            line.color = 0xFF87A95A.toInt()
            line.strokeWidth = 0.6f
            canvas.drawPath(path, line)
            val flowers = 4 + (if (garden.hollow(tip) > 0.4f) 1 else 0)
            sprites.stamp(canvas, orchidBud, ex, ey - 1f, 6f * sin(time * 0.8f + i), 0.72f)
            sprites.stamp(canvas, orchidBud, ex - 0.8f, ey - 6f, 48f, 0.66f)
            for (k in flowers - 1 downTo 0) {
                val t = 0.56f + 0.36f * k / (flowers - 1)
                val a = 1f - t
                val px = sx * a * a + 2f * a * t * cx + t * t * ex
                val py = sy * a * a + 2f * a * t * cy + t * t * ey
                val nod = 5f * sin(time * 0.75f + i + k * 0.8f)
                sprites.stamp(canvas, orchids[(i + 3) % 3], px + (if (k % 2 == 0) -1.6f else 1.6f), py + 3.5f, (if (k % 2 == 0) -14f else 12f) + nod, 0.74f - 0.07f * k)
            }
            canvas.restore()
        }
    }

    // ---- Maple -------------------------------------------------------------------------------

    /** A maple leaf hanging from its stalk, with its tip down. */
    private fun mapleLeaf(name: String, light: Int, main: Int, dark: Int): Sprite = sprites.make("maple-$name", 22f, 22f, 11f, 1f) {
        val half = floatArrayOf(0.5f, 5.2f, 5.2f, 4.4f, 4.7f, 6.4f, 9.4f, 10.4f, 7.9f, 11.4f, 9.1f, 14f, 6.2f, 13.5f, 5.6f, 15.2f, 3f, 12.4f, 3.7f, 16.9f, 1.6f, 15.8f, 0f, 19.6f)
        fun Path.leaf(k: Float) {
            moveTo(0f, 5.2f)
            for (p in half.indices step 2) lineTo(half[p] * k, 5.2f + (half[p + 1] - 5.2f) * k)
            for (p in half.size - 2 downTo 0 step 2) lineTo(-half[p] * k, 5.2f + (half[p + 1] - 5.2f) * k)
            close()
        }
        stroke(dark, 0.6f) { moveTo(0f, 0f); quadTo(0.6f, 2.6f, 0f, 5.6f) }
        shape(dark) { leaf(1f) }
        shape(-5f, 5f, 6f, 17f, light, main, darker(main, 0.82f)) { leaf(0.94f) }
        shape(0x1F000000) { moveTo(0f, 5.2f); for (p in half.indices step 2) lineTo(half[p] * 0.94f, 5.2f + (half[p + 1] - 5.2f) * 0.94f); close() }
        stroke(withAlpha(blend(light, -1, 0.4f), 0.75f), 0.35f) {
            moveTo(0f, 5.4f); lineTo(0f, 17.4f)
            for (side in intArrayOf(-1, 1)) {
                moveTo(0f, 5.8f); lineTo(side * 7.6f, 12f)
                moveTo(0f, 5.8f); lineTo(side * 4.4f, 5.6f)
                moveTo(0f, 9f); lineTo(side * 2.8f, 14.6f)
                moveTo(side * 4f, 9f); lineTo(side * 6.6f, 9.4f)
            }
        }
    }

    private val maples by lazy {
        listOf(
            mapleLeaf("crimson", 0xFFFF6A4D.toInt(), 0xFFC9252B.toInt(), 0xFF7C1019.toInt()),
            mapleLeaf("orange", 0xFFFFC04D.toInt(), 0xFFF0701A.toInt(), 0xFFA33C08.toInt()),
            mapleLeaf("gold", 0xFFFFEE8C.toInt(), 0xFFF4B321.toInt(), 0xFFB0720C.toInt()),
            mapleLeaf("rust", 0xFFF08A4B.toInt(), 0xFFA8401C.toInt(), 0xFF5F1E0C.toInt()),
        )
    }

    fun maple(canvas: Canvas, w: Float, top: Float, time: Float) {
        garden.vine(canvas, w, top, 0xFF6A4632.toInt(), 2.8f)
        val gap = 24f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.4f) * gap + (rand(i, 185) - 0.5f) * 9f
            val y = garden.vineY(x, top)
            val len = 5f + 7f * rand(i, 187) + 29f * garden.hollow(x / w) * (0.6f + 0.4f * rand(i, 189))
            val count = (len / 8f).toInt()
            path.reset()
            path.moveTo(x, y)
            for (k in 1..count) path.lineTo(whipX(x, k, i, time), y + k * 8f)
            line.color = 0xFF6A4632.toInt()
            line.strokeWidth = 0.8f
            canvas.drawPath(path, line)
            for (k in count downTo 1) {
                val lean = (if ((k + i) % 2 == 0) 30f else -32f) * (if (k == count) 0.3f else 1f)
                sprites.stamp(canvas, maples[(i + k * 3) % 4], whipX(x, k, i, time), y + k * 8f - 2f, lean + 5f * sin(time * 0.9f + i + k), 0.68f - 0.18f * k / count)
            }
        }
        val leaves = (w / 10f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 10f
            val turn = 112f * (rand(i, 191) - 0.5f) + 4f * sin(time * 0.8f + i * 1.3f)
            sprites.stamp(canvas, maples[(i * 7 + i / 4) % 4], x, garden.vineY(x, top) - 2.5f, turn, 0.6f + 0.3f * rand(i, 193))
        }
    }

    // ---- Holly -------------------------------------------------------------------------------

    private val fir by lazy {
        sprites.make("fir", 26f, 16f) {
            stroke(0xFF4A3524.toInt(), 0.9f) { moveTo(-11f, 0f); lineTo(11f, 0f) }
            for (k in 0 until 64) {
                val x = -11f + 22f * (k / 63f)
                val side = if (k % 2 == 0) 1f else -1f
                val reach = 4.6f + 2.2f * rand(k, 195)
                val tone = blend(0xFF10402A.toInt(), 0xFF4E9A56.toInt(), rand(k, 197))
                stroke(tone, 0.62f) { moveTo(x, 0f); lineTo(x + 2.4f + 1.6f * rand(k, 199), side * reach) }
            }
        }
    }
    private val hollyLeaf by lazy {
        sprites.make("holly", 13f, 21f, 6.5f, 1f) {
            shape(-4f, 0f, 5f, 18f, 0xFF5FBF63.toInt(), 0xFF1E7A3C.toInt(), 0xFF0C4A26.toInt()) {
                moveTo(0f, 0f)
                quadTo(2f, 2.4f, 5f, 2.6f); quadTo(3.4f, 5f, 3.6f, 6.6f); quadTo(5.4f, 7.4f, 5.7f, 8.6f)
                quadTo(3.8f, 10.4f, 3.6f, 12.2f); quadTo(4.6f, 13f, 4.4f, 14.4f); quadTo(1.4f, 15.6f, 0f, 19f)
                quadTo(-1.4f, 15.6f, -4.4f, 14.4f); quadTo(-4.6f, 13f, -3.6f, 12.2f); quadTo(-3.8f, 10.4f, -5.7f, 8.6f)
                quadTo(-5.4f, 7.4f, -3.6f, 6.6f); quadTo(-3.4f, 5f, -5f, 2.6f); quadTo(-2f, 2.4f, 0f, 0f)
            }
            stroke(0xB3C9F2B8.toInt(), 0.45f) {
                moveTo(0f, 1f); lineTo(0f, 17f)
                for (side in intArrayOf(-1, 1)) for (y in floatArrayOf(4f, 8f, 12f)) { moveTo(0f, y); lineTo(side * 3f, y + 0.6f) }
            }
        }
    }
    private val berry by lazy {
        sprites.make("berry", 7f, 7f) {
            ball(0f, 0f, 2.9f, 0xFFFF8A8A.toInt(), 0xFFE0202E.toInt(), 0xFF84081A.toInt(), ox = -0.9f, oy = -1f, reach = 1.35f)
            dot(-0.9f, -1.1f, 0.6f, 0xCCFFFFFF.toInt())
            dot(0.8f, 1.2f, 0.35f, 0x80300008.toInt())
        }
    }
    private val bow by lazy {
        sprites.make("bow", 30f, 28f, 15f, 8f) {
            for (side in intArrayOf(-1, 1)) {
                canvas.save()
                canvas.scale(side.toFloat(), 1f)
                shape(0f, 0f, 8f, 18f, 0xFFC4182B.toInt(), 0xFFF0394A.toInt(), 0xFF8E0D1E.toInt()) { moveTo(0f, 0f); quadTo(3f, 8f, 8.6f, 17f); lineTo(5.4f, 16.4f); lineTo(3.6f, 18.6f); quadTo(1f, 9f, -1f, 1f); close() }
                shape(0f, -6f, 6f, 6f, 0xFFFF6470.toInt(), 0xFFD91F33.toInt(), 0xFF93101F.toInt()) { moveTo(0f, 0f); cubicTo(4f, -8.6f, 13.6f, -8f, 13f, -0.4f); cubicTo(12.6f, 6f, 4f, 5f, 0f, 0f) }
                shape(0x59500010) { moveTo(1f, 0f); cubicTo(4.6f, -4.4f, 9.4f, -4.4f, 9.4f, -0.6f); cubicTo(9.2f, 2.6f, 4.4f, 2.6f, 1f, 0f) }
                stroke(0x80FFC2C2.toInt(), 0.4f) { moveTo(1.4f, -2.2f); quadTo(6f, -7.6f, 11f, -4.6f) }
                canvas.restore()
            }
            egg(0f, 0f, 2.3f, 2.7f, 0xFFFF7A82.toInt(), 0xFFD91F33.toInt(), 0xFF93101F.toInt(), oy = -1f)
        }
    }
    private val warm by lazy {
        sprites.make("warm-light", 16f, 16f) {
            ball(0f, 0f, 8f, 0xB3FFCF70.toInt(), 0x40FFB347, 0x00FFB347)
            dot(0f, 0f, 1.25f, 0xFFFFF6D8.toInt())
        }
    }

    fun holly(canvas: Canvas, w: Float, top: Float, time: Float) {
        // An evergreen garland that sags between hooks, with a bow on every hook.
        val swags = (w / 104f).toInt().coerceAtLeast(1)
        val span = w / swags
        val depth = 12f
        val sprigs = (span / 6.5f).toInt()
        for (s in 0 until swags) {
            for (k in 0..sprigs) {
                val u = k / sprigs.toFloat()
                val m = 2f * u - 1f
                val slope = Math.toDegrees(kotlin.math.atan(-4.0 * depth * m / span)).toFloat()
                val turn = slope + 34f * (rand(k + s * 31, 201) - 0.5f)
                sprites.stamp(canvas, fir, (s + u) * span, top + 1f + depth * (1f - m * m), if (k % 2 == 0) turn else turn + 180f, 0.78f + 0.2f * rand(k, 203))
            }
            for (k in 1 until 8) {
                val u = k / 8f
                val m = 2f * u - 1f
                val glow = 0.45f + 0.55f * sin(time * 1.6f + k * 2.1f + s).let { it * it }
                sprites.stamp(canvas, warm, (s + u) * span, top + 1f + depth * (1f - m * m) + 3f * (rand(k + s * 9, 205) - 0.3f), alpha = glow)
            }
            // Holly and berries at the lowest point of each sag.
            val x = (s + 0.5f) * span
            val y = top + 2f + depth
            val sway = 2f * sin(time * 0.7f + s)
            for (a in floatArrayOf(-68f, 68f, 8f)) sprites.stamp(canvas, hollyLeaf, x, y - 1f, a + sway, 0.74f)
            sprites.stamp(canvas, berry, x - 2.4f, y, sx = 0.86f)
            sprites.stamp(canvas, berry, x + 2.4f, y - 0.4f, sx = 0.86f)
            sprites.stamp(canvas, berry, x, y + 2.6f, sx = 0.92f)
        }
        for (s in 0..swags) sprites.stamp(canvas, bow, s * span, top + 1f, 2.5f * sin(time * 0.8f + s * 1.7f), 0.76f + (if (abs(s * span / w - 0.64f) < 0.12f) 0.14f else 0f))
    }
}
