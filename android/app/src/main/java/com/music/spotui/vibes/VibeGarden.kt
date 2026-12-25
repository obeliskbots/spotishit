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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.music.spotui.vibes.VibeDecor.Companion.blend
import com.music.spotui.vibes.VibeDecor.Companion.darker
import com.music.spotui.vibes.VibeDecor.Companion.rand
import com.music.spotui.vibes.VibeDecor.Companion.withAlpha
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * The flower and leaf decorations that hang along the top of the screen: wisteria, roses, daisies,
 * ivy, lemons, marigolds, tropical leaves and butterflies. The canvas unit is one dp here. Each
 * plant hangs lower between the page title and the buttons on its right, where nothing is written.
 */
internal class VibeGarden(private val sprites: Sprites) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val vine = Path()
    private var vineWidth = -1f
    private var vineTop = -1f

    /** How far below the vine something at [u] (0 left, 1 right) hangs, from 0 to 1. */
    fun hollow(u: Float): Float = exp(-((u - 0.64f) / 0.13f).pow(2))

    /** Height of the vine at [x] below [top]. */
    fun vineY(x: Float, top: Float): Float = top + 3f + 3.4f * sin(x / 41f + 0.8f) + 1.7f * sin(x / 17f)

    /** Draws a vine of [thick] dp across the screen with a thinner stem winding around it. */
    fun vine(canvas: Canvas, w: Float, top: Float, color: Int, thick: Float) {
        if (w != vineWidth || top != vineTop) {
            vineWidth = w
            vineTop = top
            vine.reset()
            var x = -6f
            vine.moveTo(x, vineY(x, top))
            while (x < w + 6f) { x += 4f; vine.lineTo(x, vineY(x, top)) }
            x = -6f
            vine.moveTo(x, vineY(x, top) + 2.2f * sin(x / 9f))
            while (x < w + 6f) { x += 3f; vine.lineTo(x, vineY(x, top) + 2.2f * sin(x / 9f)) }
        }
        line.color = darker(color, 0.7f)
        line.strokeWidth = thick
        canvas.drawPath(vine, line)
        line.color = color
        line.strokeWidth = thick * 0.45f
        canvas.drawPath(vine, line)
    }

    // ---- Leaves shared by the plants ---------------------------------------------------------

    /** A pointed leaf hanging from its stalk, [w] wide and [h] long, with a lighter middle vein. */
    fun leaf(name: String, w: Float, h: Float, dark: Int, light: Int): Sprite = sprites.make("leaf-$name", w + 2f, h + 2f, w / 2 + 1f, 1f) {
        shape(-w / 2, 0f, w / 2, h, light, dark) {
            moveTo(0f, 0f)
            cubicTo(w * 0.72f, h * 0.22f, w * 0.5f, h * 0.7f, 0f, h)
            cubicTo(-w * 0.5f, h * 0.7f, -w * 0.72f, h * 0.22f, 0f, 0f)
        }
        // The half away from the light is a little darker.
        shape(0x26000000) {
            moveTo(0f, 0f)
            cubicTo(w * 0.72f, h * 0.22f, w * 0.5f, h * 0.7f, 0f, h)
            close()
        }
        stroke(withAlpha(blend(light, -1, 0.45f), 0.75f), 0.45f) {
            moveTo(0f, h * 0.02f); lineTo(0f, h * 0.9f)
            for (k in 1..3) {
                val y = h * (0.14f + k * 0.17f)
                moveTo(0f, y); lineTo(w * 0.26f, y + h * 0.09f)
                moveTo(0f, y); lineTo(-w * 0.26f, y + h * 0.09f)
            }
        }
    }

    private val fresh by lazy { leaf("fresh", 5.6f, 12f, 0xFF3E7D3A.toInt(), 0xFF8CC765.toInt()) }
    private val deep by lazy { leaf("deep", 7f, 13f, 0xFF1D4B2A.toInt(), 0xFF4F8F4A.toInt()) }
    private val glossy by lazy { leaf("glossy", 7.5f, 18f, 0xFF1F5B2B.toInt(), 0xFF6DAE4C.toInt()) }

    // ---- Wisteria ----------------------------------------------------------------------------

    private fun raceme(index: Int, light: Int, mid: Int, dark: Int): Sprite = sprites.make("wisteria-$index", 24f, 56f, 12f, 1f) {
        stroke(0xFF7FA860.toInt(), 0.7f) { moveTo(0f, 0f); quadTo(1f, 26f, 0f, 52f) }
        val n = 92
        for (k in n downTo 0) {
            val v = k / n.toFloat()
            val spread = 9.2f * (1f - v).pow(0.75f) * (0.45f + 0.55f * (v * 7f).coerceAtMost(1f))
            val x = (rand(k, 71 + index) - 0.5f) * 2f * spread
            val y = 3f + v * 49f + (rand(k, 73 + index) - 0.5f) * 2f
            val r = 3.3f * (1f - 0.6f * v) * (0.85f + 0.3f * rand(k, 79))
            val tone = (v * 1.1f + (rand(k, 83) - 0.5f) * 0.35f).coerceIn(0f, 1f)
            val petal = if (tone < 0.5f) blend(light, mid, tone * 2f) else blend(mid, dark, tone * 2f - 1f)
            // The open petal at the back, then the darker keel in front of it.
            egg(x, y, r, r * 0.88f, blend(petal, -1, 0.35f), petal, darker(petal, 0.82f), oy = -r * 0.35f, reach = 1.25f)
            if (v < 0.8f) {
                oval(x, y + r * 0.42f, r * 0.42f, r * 0.55f, blend(dark, mid, 0.25f))
                dot(x, y - r * 0.18f, r * 0.2f, 0xFFFFF3B8.toInt())
            }
        }
    }

    private val racemes by lazy {
        listOf(
            raceme(0, 0xFFEBDDFF.toInt(), 0xFFB08BEF.toInt(), 0xFF6B43C4.toInt()),
            raceme(1, 0xFFE2D2FF.toInt(), 0xFF9C74E4.toInt(), 0xFF5733AE.toInt()),
            raceme(2, 0xFFF7E3FF.toInt(), 0xFFCF9DF0.toInt(), 0xFF8A4FCB.toInt()),
        )
    }

    fun wisteria(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF7A5C45.toInt(), 2.6f)
        val gap = 27f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.35f) * gap + (rand(i, 5) - 0.5f) * 9f
            val u = x / w
            val size = 0.46f + 0.22f * rand(i, 7) + 0.42f * hollow(u)
            val sway = sin(time * (0.55f + 0.25f * rand(i, 3)) + i * 1.4f)
            canvas.save()
            canvas.translate(x, vineY(x, top) + 1f)
            canvas.rotate(sway * 3.2f)
            // The cluster bends a little as it swings.
            canvas.skew(sway * 0.035f, 0f)
            sprites.stamp(canvas, racemes[i % 3], 0f, 0f, sx = 0.72f + 0.35f * size, sy = size)
            canvas.restore()
        }
        // Young leaves in pairs along the vine.
        val leaves = (w / 13f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 13f + 4f
            val turn = (if (i % 2 == 0) 48f else -52f) + 18f * (rand(i, 11) - 0.5f) + 3f * sin(time * 0.8f + i)
            sprites.stamp(canvas, fresh, x, vineY(x, top), turn, 0.7f + 0.35f * rand(i, 13))
            if (i % 3 == 0) sprites.stamp(canvas, fresh, x + 3f, vineY(x, top) - 1f, 180f - turn * 0.7f, 0.6f)
        }
    }

    // ---- Roses -------------------------------------------------------------------------------

    private fun rose(name: String, deep: Int, main: Int, light: Int): Sprite = sprites.make("rose-$name", 24f, 24f) {
        val r = 10.4f
        // Three rings of petals, each lighter at its rim and darker where it goes under the next.
        val rings = listOf(floatArrayOf(5f, 0.46f, 0.6f, 0f), floatArrayOf(5f, 0.3f, 0.5f, 36f), floatArrayOf(4f, 0.17f, 0.38f, 12f))
        dot(0f, 0f, r * 0.8f, deep)
        rings.forEachIndexed { ring, (count, away, size, start) ->
            for (k in 0 until count.toInt()) {
                turned(start + k * 360f / count) {
                    val cx = r * away
                    ball(cx + 0.35f, 0.5f, r * size, withAlpha(-0x1000000, 0.32f), withAlpha(-0x1000000, 0.32f), 0)
                    ball(cx, 0f, r * size, deep, blend(deep, main, 0.75f), main, light, ox = -r * size * 0.75f, reach = 1.75f)
                    stroke(withAlpha(blend(light, -1, 0.35f), 0.55f - ring * 0.1f), 0.4f) {
                        addArc(cx - r * size, -r * size, cx + r * size, r * size, -62f, 124f)
                    }
                }
            }
        }
        ball(0f, 0f, r * 0.24f, deep, blend(deep, main, 0.6f), main)
        stroke(darker(deep, 0.75f), 0.55f) {
            addArc(-1.5f, -1.5f, 1.5f, 1.5f, 20f, 250f)
            addArc(-2.6f, -2.5f, 2.4f, 2.5f, 200f, 170f)
        }
    }

    private fun bud(name: String, deep: Int, main: Int, light: Int): Sprite = sprites.make("bud-$name", 9f, 14f, 4.5f, 1f) {
        egg(0f, 7f, 3.2f, 4.6f, light, main, deep, ox = -1f, oy = -2f, reach = 1.2f)
        stroke(darker(deep, 0.9f), 0.4f) { moveTo(-0.6f, 11.2f); quadTo(1.6f, 8f, 0.4f, 4f) }
        for (a in intArrayOf(-28, 0, 28)) turned(a.toFloat()) {
            shape(0xFF3E7D3A.toInt()) { moveTo(-1f, 1f); quadTo(-1.6f, 4.5f, 0f, 7.2f); quadTo(1.6f, 4.5f, 1f, 1f); close() }
        }
    }

    private val roses by lazy {
        listOf(
            rose("red", 0xFF6A0A20.toInt(), 0xFFC71F43.toInt(), 0xFFFF6E8C.toInt()),
            rose("pink", 0xFFA8386A.toInt(), 0xFFF183AC.toInt(), 0xFFFFD0E0.toInt()),
            rose("cream", 0xFFC49A7C.toInt(), 0xFFF4DEC8.toInt(), 0xFFFFFFFF.toInt()),
        )
    }
    private val buds by lazy {
        listOf(
            bud("red", 0xFF6A0A20.toInt(), 0xFFC71F43.toInt(), 0xFFFF6E8C.toInt()),
            bud("pink", 0xFFA8386A.toInt(), 0xFFF183AC.toInt(), 0xFFFFD0E0.toInt()),
        )
    }

    fun roses(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF4F7A3E.toInt(), 1.9f)
        val gap = 21f
        val n = (w / gap).toInt() + 1
        // Shoots with a few leaves and a bud hang between the flowers.
        for (i in 0..n) {
            if (i % 2 == 0) continue
            val x = (i + 0.1f) * gap
            val len = 9f + 7f * rand(i, 17) + 24f * hollow(x / w)
            val y = vineY(x, top)
            val sway = sin(time * 0.7f + i * 1.9f)
            path.reset()
            path.moveTo(x, y)
            path.quadTo(x + 2.5f, y + len * 0.5f, x + sway * 1.6f, y + len)
            line.color = 0xFF4F7A3E.toInt()
            line.strokeWidth = 0.9f
            canvas.drawPath(path, line)
            var at = 5f
            var side = 1f
            while (at < len - 1f) {
                sprites.stamp(canvas, deep, x + sway * 1.6f * at / len + 1.2f * sin(PI.toFloat() * at / len), y + at, side * 52f + sway * 4f, 0.55f)
                at += 6.5f
                side = -side
            }
            sprites.stamp(canvas, buds[i / 2 % 2], x + sway * 1.6f, y + len - 1f, sway * 6f, 0.85f)
        }
        val leaves = (w / 10f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 10f
            val turn = (if (i % 2 == 0) 62f else -58f) + 30f * (rand(i, 19) - 0.5f) + 2.5f * sin(time * 0.7f + i)
            sprites.stamp(canvas, deep, x, vineY(x, top) + 0.5f, turn, 0.7f + 0.3f * rand(i, 21))
            if (i % 2 == 0) sprites.stamp(canvas, deep, x + 4f, vineY(x, top), 180f + turn * 0.6f, 0.6f)
        }
        for (i in 0..n) {
            val x = (i + 0.6f) * gap + (rand(i, 23) - 0.5f) * 5f
            val y = vineY(x, top) + 1.5f + 3f * (rand(i, 25) - 0.3f)
            val size = 0.62f + 0.34f * rand(i, 27)
            sprites.stamp(canvas, roses[ROSE_ORDER[i % ROSE_ORDER.size]], x, y, i * 47f + 2.5f * sin(time * 0.6f + i * 2f), size)
        }
    }

    // ---- Daisies -----------------------------------------------------------------------------

    private val daisy by lazy {
        sprites.make("daisy", 20f, 20f) {
            for (layer in 0..1) {
                val shade = if (layer == 0) 0xFFB9C1DA.toInt() else 0xFFFFFFFF.toInt()
                for (k in 0 until 11) turned(k * 32.73f + layer * 16.4f) {
                    egg(0f, if (layer == 0) -5.3f else -5.8f, 1.5f, 3.6f, shade, shade, blend(shade, 0xFFAEB4D0.toInt(), 0.5f), oy = -2f, reach = 1.5f)
                }
            }
            dot(0.2f, 0.4f, 3f, 0x33000000)
            ball(0f, 0f, 2.8f, 0xFFFFE66B.toInt(), 0xFFFFC526.toInt(), 0xFFD98A0B.toInt(), ox = -0.8f, oy = -0.9f, reach = 1.4f)
            for (k in 0 until 26) {
                val a = k * 2.4f
                val r = 0.5f * kotlin.math.sqrt(k.toFloat())
                dot(cos(a) * r, sin(a) * r, 0.24f, if (k % 2 == 0) 0xFFFFF0A0.toInt() else 0xFFC97A08.toInt())
            }
        }
    }

    fun daisies(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF79B356.toInt(), 1.2f)
        val leaves = (w / 15f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 15f + 7f
            sprites.stamp(canvas, fresh, x, vineY(x, top), (if (i % 2 == 0) 65f else -65f) + 3f * sin(time + i), 0.62f)
        }
        val gap = 25f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.5f) * gap
            val y = vineY(x, top)
            // Every other place carries a chain of flowers; the others a single one on the vine.
            val chain = if (i % 2 == 0) 0 else 1 + (rand(i, 31) * 1.4f + 2.4f * hollow(x / w)).toInt()
            val sway = sin(time * 0.75f + i * 1.3f)
            if (chain > 0) {
                path.reset()
                path.moveTo(x, y)
                path.quadTo(x + 1f, y + chain * 6f, x + sway * 0.9f * chain, y + chain * 13f)
                line.color = 0xFF79B356.toInt()
                line.strokeWidth = 0.8f
                canvas.drawPath(path, line)
            }
            for (k in chain downTo 1) sprites.stamp(canvas, daisy, x + sway * 0.9f * k, y + k * 13f, sway * 9f + k * 40f, 0.72f - 0.08f * k)
            sprites.stamp(canvas, daisy, x, y, i * 31f + 5f * sway, 0.72f + 0.26f * rand(i, 33))
        }
    }

    // ---- Ivy ---------------------------------------------------------------------------------

    private fun ivyLeaf(name: String, dark: Int, light: Int, rim: Int): Sprite = sprites.make("ivy-$name", 14f, 14f, 7f, 1f) {
        fun Path.lobes(k: Float) {
            moveTo(0f, 0.6f)
            cubicTo(2.4f * k, -1.2f, 5f * k, 0.4f, 6.3f * k, 2.6f)
            cubicTo(4.6f * k, 3.6f, 4.4f * k, 4.6f, 4.9f * k, 7.6f * k)
            cubicTo(3.2f * k, 7f * k, 1.6f * k, 8f * k, 0f, 12.2f * k)
            cubicTo(-1.6f * k, 8f * k, -3.2f * k, 7f * k, -4.9f * k, 7.6f * k)
            cubicTo(-4.4f * k, 4.6f, -4.6f * k, 3.6f, -6.3f * k, 2.6f)
            cubicTo(-5f * k, 0.4f, -2.4f * k, -1.2f, 0f, 0.6f)
        }
        shape(rim) { lobes(1f) }
        shape(-4f, 0f, 4f, 11f, light, dark) { lobes(0.88f) }
        stroke(withAlpha(blend(light, -1, 0.55f), 0.7f), 0.4f) {
            moveTo(0f, 0.8f); lineTo(0f, 9f)
            moveTo(0f, 1.2f); lineTo(4.4f, 3f)
            moveTo(0f, 1.2f); lineTo(-4.4f, 3f)
            moveTo(0f, 2.6f); lineTo(3.2f, 6f)
            moveTo(0f, 2.6f); lineTo(-3.2f, 6f)
        }
    }

    private val ivyLeaves by lazy {
        listOf(
            ivyLeaf("dark", 0xFF1B4A2B.toInt(), 0xFF3F8A48.toInt(), 0xFF173F25.toInt()),
            ivyLeaf("mid", 0xFF2C6B35.toInt(), 0xFF6DB05A.toInt(), 0xFF2A5F31.toInt()),
            ivyLeaf("cream", 0xFF2F6E3C.toInt(), 0xFF7DB968.toInt(), 0xFFE9EFC4.toInt()),
        )
    }

    fun ivy(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF5D6B3A.toInt(), 1.8f)
        val gap = 19f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.4f) * gap + (rand(i, 35) - 0.5f) * 8f
            val u = x / w
            val len = 11f + 15f * rand(i, 37) + 34f * hollow(u) * (0.6f + 0.4f * rand(i, 39))
            val y = vineY(x, top)
            // The strand is a chain of short pieces, each a little further along in its swing.
            path.reset()
            path.moveTo(x, y)
            val step = 5.2f
            val count = (len / step).toInt()
            for (k in 1..count) path.lineTo(strandX(x, k, i, time), y + k * step)
            line.color = 0xFF5D6B3A.toInt()
            line.strokeWidth = 0.7f
            canvas.drawPath(path, line)
            for (k in count downTo 1) {
                val side = if ((k + i) % 2 == 0) 1f else -1f
                val size = 0.78f - 0.34f * k / (count + 1f)
                sprites.stamp(canvas, ivyLeaves[(i * 2 + k) % 3], strandX(x, k, i, time), y + k * step, side * (38f + 14f * rand(k, 41 + i)) + 4f * sin(time + k), size)
            }
        }
        val leaves = (w / 8.5f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 8.5f
            val turn = 140f * (rand(i, 43) - 0.5f) + 2.5f * sin(time * 0.8f + i)
            sprites.stamp(canvas, ivyLeaves[(i * 5) % 3], x, vineY(x, top) - 2f + 3f * rand(i, 45), turn, 0.66f + 0.34f * rand(i, 47))
        }
    }

    private fun strandX(x: Float, k: Int, i: Int, time: Float): Float =
        x + 0.42f * k * sin(time * 0.8f + i * 1.1f - k * 0.32f) + 1.3f * sin(k * 0.9f + i)

    // ---- Lemons ------------------------------------------------------------------------------

    private val lemon by lazy {
        sprites.make("lemon", 18f, 24f, 9f, 1f) {
            fun Path.fruit() {
                moveTo(0f, 1.4f)
                cubicTo(5f, 1.8f, 8f, 6.4f, 7.4f, 11.4f)
                cubicTo(6.9f, 16f, 3.6f, 18.4f, 1.9f, 19.4f)
                cubicTo(1.4f, 20.8f, -1.4f, 20.8f, -1.9f, 19.4f)
                cubicTo(-3.6f, 18.4f, -6.9f, 16f, -7.4f, 11.4f)
                cubicTo(-8f, 6.4f, -5f, 1.8f, 0f, 1.4f)
            }
            canvas.save()
            canvas.clipPath(Path().apply { fruit() })
            ball(0f, 10f, 14f, 0xFFFFF7A8.toInt(), 0xFFFFE23D.toInt(), 0xFFF5BE12.toInt(), 0xFFB97C06.toInt(), ox = -3f, oy = -4f, reach = 1.02f)
            for (k in 0 until 60) dot((rand(k, 51) - 0.5f) * 15f, 2f + rand(k, 53) * 18f, 0.28f, 0x26895F00)
            egg(-3f, 7f, 1.9f, 3.4f, 0xCCFFFFFF.toInt(), 0x00FFFFFF)
            canvas.restore()
            oval(0f, 1.6f, 1.7f, 0.9f, 0xFF4B7A32.toInt())
        }
    }

    private val blossom by lazy {
        sprites.make("lemon-blossom", 13f, 13f) {
            for (k in 0 until 5) turned(k * 72f) {
                egg(0f, -3.4f, 1.75f, 2.9f, 0xFFFFFFFF.toInt(), 0xFFFFFBF2.toInt(), 0xFFE5D3DD.toInt(), oy = -1f, reach = 1.3f)
            }
            for (k in 0 until 8) turned(k * 45f + 10f) { dot(0f, -1.5f, 0.42f, 0xFFF6B81E.toInt()) }
            dot(0f, 0f, 0.9f, 0xFFDDE27A.toInt())
        }
    }

    fun lemons(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF7B6A41.toInt(), 2.2f)
        val leaves = (w / 9.5f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 9.5f - 2f
            val turn = 150f * (rand(i, 55) - 0.5f) + 2.5f * sin(time * 0.7f + i)
            sprites.stamp(canvas, glossy, x, vineY(x, top) - 1f, turn, 0.62f + 0.34f * rand(i, 57))
        }
        val gap = 38f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.42f) * gap + (rand(i, 59) - 0.5f) * 8f
            val y = vineY(x, top)
            val len = 3f + 5f * rand(i, 61) + 16f * hollow(x / w)
            val sway = sin(time * 0.85f + i * 1.7f) * 4f
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(sway)
            line.color = 0xFF5C7A3A.toInt()
            line.strokeWidth = 1f
            canvas.drawLine(0f, 0f, 0f, len, line)
            sprites.stamp(canvas, glossy, 0f, len * 0.6f, -64f, 0.62f)
            sprites.stamp(canvas, lemon, 0f, len - 1f, (rand(i, 63) - 0.5f) * 16f, 0.78f + 0.2f * rand(i, 65))
            sprites.stamp(canvas, glossy, 0f, len * 0.8f, 52f, 0.55f)
            canvas.restore()
        }
        for (i in 0..n) {
            val x = (i + 0.95f) * gap
            val y = vineY(x, top) + 1.5f
            sprites.stamp(canvas, blossom, x, y, i * 40f + 3f * sin(time + i), 0.9f)
            if (i % 2 == 0) sprites.stamp(canvas, blossom, x + 7f, y - 2.5f, i * 70f, 0.66f)
        }
    }

    // ---- Marigolds ---------------------------------------------------------------------------

    private fun marigold(name: String, deep: Int, main: Int, light: Int): Sprite = sprites.make("marigold-$name", 17f, 17f) {
        dot(0f, 0.5f, 7.6f, 0x40000000)
        dot(0f, 0f, 6.8f, deep)
        // Rings of ruffled petals, lighter towards the middle.
        for (ring in 0..5) {
            val r = 6.6f - ring * 1.25f
            val count = (6 + r * 2.4f).toInt()
            for (k in 0 until count) {
                val a = (k + 0.5f * (ring % 2)) * 2f * PI.toFloat() / count + rand(k, 67 + ring) * 0.2f
                val x = cos(a) * r
                val y = sin(a) * r
                val tone = blend(main, light, ring / 5f * 0.8f + 0.2f * rand(k, 69 + ring))
                ball(x, y, 1.65f, tone, blend(tone, main, 0.4f), blend(deep, main, 0.35f), ox = x * 0.06f, oy = y * 0.06f - 0.3f, reach = 1.15f)
            }
        }
        dot(0f, 0f, 0.9f, blend(main, deep, 0.4f))
    }

    private val marigolds by lazy {
        listOf(
            marigold("orange", 0xFFB53A06.toInt(), 0xFFFF7A1A.toInt(), 0xFFFFB45A.toInt()),
            marigold("yellow", 0xFFC47A05.toInt(), 0xFFFFC01F.toInt(), 0xFFFFEE8A.toInt()),
        )
    }
    private val mango by lazy { leaf("mango", 6f, 20f, 0xFF1E5A2A.toInt(), 0xFF5DA548.toInt()) }
    private val bell by lazy {
        sprites.make("bell", 10f, 12f, 5f, 1f) {
            shape(-4f, 0f, 4f, 0f, 0xFFFFE9A0.toInt(), 0xFFE0A62A.toInt(), 0xFF8A5A0C.toInt()) {
                moveTo(-1f, 0f); lineTo(1f, 0f)
                cubicTo(3f, 1.5f, 2.4f, 5f, 4.2f, 7.4f)
                lineTo(-4.2f, 7.4f)
                cubicTo(-2.4f, 5f, -3f, 1.5f, -1f, 0f)
            }
            oval(0f, 7.5f, 4.2f, 0.9f, 0xFF8A5A0C.toInt())
            dot(0f, 9f, 1.2f, 0xFFE0A62A.toInt())
        }
    }

    fun marigolds(canvas: Canvas, w: Float, top: Float, time: Float) {
        // Garlands sag between hooks, and a string of flowers hangs from each hook.
        val swags = (w / 96f).toInt().coerceAtLeast(1)
        val span = w / swags
        val depth = 15f
        for (s in 0..swags) {
            val x = s * span
            for (side in -1..1) sprites.stamp(canvas, mango, x + side * 3f, top, -side * 30f + 2f * sin(time * 0.7f + s), 0.95f)
        }
        val beads = (span / 8.6f).toInt().coerceAtLeast(4)
        for (s in 0 until swags) {
            val swing = 0.5f * sin(time * 0.6f + s * 1.2f)
            for (k in 0..beads) {
                val u = k / beads.toFloat()
                val m = 2f * u - 1f
                sprites.stamp(canvas, marigolds[(k + s) % 2], (s + u) * span + swing * (1f - m * m) * 2f, top + 1f + depth * (1f - m * m), k * 33f, 0.66f)
            }
        }
        for (s in 0..swags) {
            val x = s * span
            val count = 2 + (if (abs(x / w - 0.64f) < 0.12f) 2 else 0)
            canvas.save()
            canvas.translate(x, top + 2f)
            canvas.rotate(sin(time * 0.8f + s * 1.6f) * 3f)
            for (k in 0 until count) sprites.stamp(canvas, marigolds[(k + 1) % 2], 0f, k * 9.4f, k * 40f, 0.76f)
            sprites.stamp(canvas, bell, 0f, count * 9.4f - 4.5f, 2f * sin(time * 1.9f + s), 0.95f)
            canvas.restore()
        }
    }

    // ---- Tropical ----------------------------------------------------------------------------

    private val monstera by lazy {
        sprites.make("monstera", 40f, 42f, 20f, 2f) {
            shape(-14f, 0f, 14f, 36f, 0xFF5BB25A.toInt(), 0xFF1D6B3C.toInt(), 0xFF0E4429.toInt()) {
                moveTo(0f, 5f)
                cubicTo(5f, -2f, 18f, 0f, 18.4f, 13f)
                cubicTo(18.6f, 25f, 8f, 33f, 0f, 38f)
                cubicTo(-8f, 33f, -18.6f, 25f, -18.4f, 13f)
                cubicTo(-18f, 0f, -5f, -2f, 0f, 5f)
            }
            // The leaf's cuts and holes are taken out of it.
            fill.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            for (side in intArrayOf(-1, 1)) for ((y, reach) in listOf(9f to 7f, 16f to 6f, 23f to 5f)) {
                shape(0) {
                    moveTo(side * 20f, y - 0.6f)
                    quadTo(side * (reach + 6f), y - 1f, side * reach, y + 1.6f)
                    quadTo(side * (reach + 6f), y + 3f, side * 20f, y + 3.6f)
                    close()
                }
            }
            for (side in intArrayOf(-1, 1)) for (y in floatArrayOf(12f, 18.5f, 25f)) canvas.drawOval(side * 3.6f - 0.9f, y - 1.5f, side * 3.6f + 0.9f, y + 1.5f, fill)
            fill.xfermode = null
            stroke(0xB3A9DB8A.toInt(), 0.6f) {
                moveTo(0f, 4f); lineTo(0f, 35f)
                for (side in intArrayOf(-1, 1)) for (y in floatArrayOf(6f, 12.5f, 19.5f, 26f)) { moveTo(0f, y); quadTo(side * 6f, y, side * 12f, y + 2f) }
            }
        }
    }

    private val palm by lazy {
        sprites.make("palm", 46f, 64f, 23f, 2f) {
            for (side in intArrayOf(-1, 1)) for (k in 0 until 19) {
                val v = k / 18f
                val y = 5f + v * 52f
                val len = 21f * sin(PI.toFloat() * (0.18f + 0.76f * v)).coerceAtLeast(0.15f)
                val drop = 7f + 6f * v
                val tone = blend(0xFF2E8B4A.toInt(), 0xFF8FD06A.toInt(), 0.25f + 0.55f * rand(k, 75 + side))
                shape(0f, y, side * len, y + drop, darker(tone, 0.62f), tone) {
                    moveTo(0f, y)
                    quadTo(side * len * 0.55f, y - 1f, side * len, y + drop)
                    quadTo(side * len * 0.45f, y + 3.2f, 0f, y + 2.2f)
                    close()
                }
            }
            stroke(0xFFB6D98A.toInt(), 0.8f) { moveTo(0f, 0f); lineTo(0f, 58f) }
        }
    }

    private fun hibiscus(name: String, deep: Int, main: Int, light: Int): Sprite = sprites.make("hibiscus-$name", 32f, 32f) {
        for (k in 0 until 5) turned(k * 72f + 8f) {
            dot(0.6f, -7f, 6.9f, 0x2E000000)
            shape(0f, 0f, 0f, -14.5f, deep, main, light) {
                moveTo(0f, 0f)
                cubicTo(-5f, -3f, -9f, -9f, -5.6f, -13f)
                cubicTo(-3.8f, -15f, -2f, -13.4f, 0f, -14.6f)
                cubicTo(2f, -13.4f, 3.8f, -15f, 5.6f, -13f)
                cubicTo(9f, -9f, 5f, -3f, 0f, 0f)
            }
            stroke(withAlpha(deep, 0.55f), 0.35f) {
                for (d in -2..2) { moveTo(0f, -2f); quadTo(d * 1.4f, -7f, d * 2.3f, -11.6f) }
            }
        }
        ball(0f, 0f, 2.6f, darker(deep, 0.7f), deep, withAlpha(deep, 0f))
        stroke(0xFFFFE9B0.toInt(), 0.9f) { moveTo(0f, 0f); quadTo(3.4f, 1.4f, 7.4f, 5.2f) }
        for (k in 0 until 9) dot(3.6f + k * 0.52f + 0.8f * (rand(k, 77) - 0.5f), 2f + k * 0.48f + 1.8f * (rand(k, 78) - 0.5f), 0.55f, 0xFFFFC928.toInt())
    }

    private val hibiscuses by lazy {
        listOf(
            hibiscus("red", 0xFF8E0B2B.toInt(), 0xFFF0334F.toInt(), 0xFFFF8A7A.toInt()),
            hibiscus("yellow", 0xFFC0392B.toInt(), 0xFFFFB32E.toInt(), 0xFFFFE88C.toInt()),
            hibiscus("pink", 0xFFA3195B.toInt(), 0xFFFF6FA8.toInt(), 0xFFFFC6DD.toInt()),
        )
    }

    fun tropical(canvas: Canvas, w: Float, top: Float, time: Float) {
        val gap = 34f
        val n = (w / gap).toInt() + 1
        // Leaves reach in from above the edge, palms behind the broad ones.
        for (i in 0..n) {
            val x = i * gap - 4f
            sprites.stamp(canvas, palm, x, top - 13f, 58f * sin(i * 2.4f) + 2.2f * sin(time * 0.6f + i * 1.3f), 0.62f + 0.12f * rand(i, 81) + 0.16f * hollow(x / w))
        }
        for (i in 0..n) {
            val x = (i + 0.5f) * gap
            if (i % 2 == 1 || hollow(x / w) > 0.6f) {
                sprites.stamp(canvas, monstera, x, top - 9f, 34f * sin(i * 1.7f + 1f) + 2.5f * sin(time * 0.5f + i), 0.72f + 0.2f * rand(i, 85) + 0.22f * hollow(x / w))
            }
        }
        val flowers = (w / 62f).toInt() + 1
        for (i in 0..flowers) {
            val x = (i + 0.35f) * 62f
            sprites.stamp(canvas, hibiscuses[i % 3], x, top + 3f + 5f * rand(i, 87), i * 51f + 2f * sin(time * 0.6f + i), 0.74f + 0.16f * rand(i, 89))
        }
    }

    // ---- Butterflies -------------------------------------------------------------------------

    /** The right pair of wings; the left pair is the same picture mirrored. */
    private fun wings(name: String, dark: Int, main: Int, light: Int): Sprite = sprites.make("wings-$name", 19f, 26f, 1f, 12f) {
        fun Path.fore(k: Float) {
            moveTo(0f, -1f)
            cubicTo(3f * k, -8f * k, 10f * k, -13f * k, 15.6f * k, -10.6f * k)
            cubicTo(17f * k, -7f * k, 13.4f * k, -1f * k, 9f * k, 0.6f)
            cubicTo(5f * k, 1.4f, 2f, 0.6f, 0f, -1f)
        }
        fun Path.hind(k: Float) {
            moveTo(0f, 0f)
            cubicTo(4f * k, 0.4f, 10.6f * k, 1.6f, 11f * k, 5.4f * k)
            cubicTo(11f * k, 9.6f * k, 6.6f * k, 12.6f * k, 4.2f * k, 10.4f * k)
            cubicTo(2f, 8f * k, 0.6f, 4f, 0f, 0f)
        }
        shape(dark) { hind(1f) }
        shape(0f, 0f, 9f, 9f, light, main, darker(main, 0.75f)) { hind(0.82f) }
        shape(dark) { fore(1f) }
        shape(0f, 0f, 13f, -9f, light, main, darker(main, 0.8f)) { fore(0.84f) }
        stroke(withAlpha(dark, 0.7f), 0.45f) {
            moveTo(0.4f, -1f); quadTo(6f, -6f, 12.6f, -9f)
            moveTo(0.4f, -1f); quadTo(6f, -3.6f, 12.4f, -4.8f)
            moveTo(0.4f, 0f); quadTo(5f, 3f, 8.6f, 5.4f)
            moveTo(0.4f, 0f); quadTo(3f, 5f, 4.8f, 9f)
        }
        for ((x, y) in listOf(14.6f to -9.6f, 14.9f to -7f, 13.6f to -4f, 10.2f to 5f, 9f to 8.4f, 6.2f to 10.8f)) dot(x, y, 0.55f, 0xE6FFFFFF.toInt())
    }

    private val wingSets by lazy {
        listOf(
            wings("blue", 0xFF0B1230.toInt(), 0xFF2F7DFF.toInt(), 0xFFA6E9FF.toInt()),
            wings("orange", 0xFF1C0E08.toInt(), 0xFFFF8A1F.toInt(), 0xFFFFD36B.toInt()),
            wings("violet", 0xFF1B0E2E.toInt(), 0xFFA05BFF.toInt(), 0xFFF0C6FF.toInt()),
            wings("mint", 0xFF08211C.toInt(), 0xFF2FCBA0.toInt(), 0xFFD6FFE6.toInt()),
        )
    }

    fun butterflies(canvas: Canvas, w: Float, top: Float, time: Float) {
        vine(canvas, w, top, 0xFF5E8C4A.toInt(), 1.2f)
        val leaves = (w / 11f).toInt() + 1
        for (i in 0..leaves) {
            val x = i * 11f + 3f
            sprites.stamp(canvas, fresh, x, vineY(x, top), (if (i % 2 == 0) 58f else -60f) + 24f * (rand(i, 91) - 0.5f) + 3f * sin(time * 0.8f + i), 0.6f + 0.25f * rand(i, 93))
            if (i % 4 == 1) sprites.stamp(canvas, blossom, x + 2f, vineY(x, top) + 1f, i * 30f, 0.62f)
        }
        val gap = 58f
        val n = (w / gap).toInt() + 1
        for (i in 0..n) {
            val x = (i + 0.45f) * gap + (rand(i, 95) - 0.5f) * 14f
            val u = x / w
            // Every other butterfly rests on the vine; the rest hover just below it.
            val hover = i % 2 == 1 || hollow(u) > 0.5f
            val size = 0.62f + 0.22f * rand(i, 97) + 0.2f * hollow(u)
            val y = vineY(x, top) + if (hover) 15f + 12f * hollow(u) + 2.6f * sin(time * 1.1f + i * 2f) else 1f
            val beat = if (hover) time * 5.2f + i * 1.7f else time * 1.3f + i * 2.3f
            val open = 0.3f + 0.7f * abs(cos(beat))
            canvas.save()
            canvas.translate(x + if (hover) 3f * sin(time * 0.7f + i) else 0f, y)
            canvas.rotate((rand(i, 99) - 0.5f) * 56f + if (hover) 5f * sin(time * 0.9f + i) else 0f)
            val set = wingSets[i % wingSets.size]
            sprites.stamp(canvas, set, 0f, 0f, sx = -size * open, sy = size)
            sprites.stamp(canvas, set, 0f, 0f, sx = size * open, sy = size)
            line.color = 0xFF17110F.toInt()
            line.strokeWidth = 1.7f * size
            canvas.drawLine(0f, -3.4f * size, 0f, 5f * size, line)
            line.strokeWidth = 0.4f
            canvas.drawLine(0f, -3.6f * size, -3.2f * size, -8.6f * size, line)
            canvas.drawLine(0f, -3.6f * size, 3.2f * size, -8.6f * size, line)
            canvas.restore()
        }
    }

    private companion object {
        /** The colours of the roses along the vine, as indices of the painted ones. */
        val ROSE_ORDER = intArrayOf(0, 1, 0, 2, 1, 0, 1, 2)
    }
}
