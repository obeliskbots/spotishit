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
import android.graphics.RectF
import com.music.spotui.ui.components.FRAME_STEP_MS
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Simulates and draws one particle effect on an Android [Canvas]. The same field serves the
 * full-screen overlay, the studio's preview cards and the Settings thumbnail.
 *
 * The number of particles follows the drawing area, so a small preview holds only a few. All
 * state lives in preallocated arrays and paths; a frame allocates nothing.
 *
 * @param density pixels per dp.
 * @param tint the theme accent, used by music notes and some fireworks.
 * @param tint2 the theme highlight, used by music notes and some fireworks.
 */
class VibeField(
    val kind: Particles,
    private val amount: Float,
    private val density: Float,
    private val tint: Int = 0xFFFFFFFF.toInt(),
    private val tint2: Int = 0xFFFF5364.toInt(),
    seed: Long = 7L,
) {
    private val rnd = Random(seed)
    private var width = 0f
    private var height = 0f
    private var count = 0
    private var time = 0f

    private var x = FloatArray(0)
    private var y = FloatArray(0)
    private var vx = FloatArray(0)
    private var vy = FloatArray(0)
    private var size = FloatArray(0)
    private var rot = FloatArray(0)
    private var spin = FloatArray(0)
    private var phase = FloatArray(0)
    private var alpha = FloatArray(0)
    private var life = FloatArray(0)
    private var color = IntArray(0)
    private var variant = IntArray(0)

    // Fireworks keep their own pool of sparks.
    private val sparkMax = 4 * SPARKS
    private val sx = FloatArray(sparkMax)
    private val sy = FloatArray(sparkMax)
    private val svx = FloatArray(sparkMax)
    private val svy = FloatArray(sparkMax)
    private val slife = FloatArray(sparkMax)
    private val scolor = IntArray(sparkMax)
    private var nextBurst = 0.4f
    private val flashX = FloatArray(4)
    private val flashY = FloatArray(4)
    private val flashLife = FloatArray(4)
    private val flashColor = IntArray(4)

    // A shooting star crosses the sky every few seconds when the stars effect runs.
    private var shootT = -1f
    private var shootX = 0f
    private var shootY = 0f
    private var nextShoot = 3f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val heart = Path()
    private val petal = Path()
    private val leaf = Path()
    private val bat = Path()

    /**
     * Milliseconds between frames. Every effect follows the shared Vibes clock, about 30 frames
     * a second, which keeps falling and drifting shapes smooth without drawing more than needed.
     */
    val frameMs: Long = FRAME_STEP_MS

    init {
        buildShapes()
    }

    private fun dp(v: Float) = v * density
    private fun r(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)

    /** Number of particles on a phone-sized screen at the medium amount. */
    private fun base(): Int = when (kind) {
        Particles.OFF, Particles.SEASONAL -> 0
        Particles.SNOW -> 46
        Particles.RAIN -> 70
        Particles.HEARTS -> 16
        Particles.CONFETTI -> 38
        Particles.STARS -> 60
        Particles.BUBBLES -> 20
        Particles.FIREFLIES -> 18
        Particles.PETALS -> 24
        Particles.LEAVES -> 16
        Particles.EMBERS -> 28
        Particles.NOTES -> 12
        Particles.BATS -> 6
        Particles.FIREWORKS -> 0
    }

    /** Sets the drawing area; the first call (or a large change) scatters the particles over it. */
    fun resize(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        if (width > 0f && height > 0f && abs(w - width) < dp(40f) && abs(h - height) < dp(40f)) {
            width = w; height = h
            return
        }
        width = w; height = h
        val area = (w / density) * (h / density)
        val reference = 400f * 860f
        val scale = (area / reference).coerceIn(0.12f, 1.8f)
        val n = if (base() == 0) 0 else max(if (kind == Particles.BATS) 2 else 4, (base() * amount * scale).toInt())
        count = n
        x = FloatArray(n); y = FloatArray(n); vx = FloatArray(n); vy = FloatArray(n)
        size = FloatArray(n); rot = FloatArray(n); spin = FloatArray(n); phase = FloatArray(n)
        alpha = FloatArray(n); life = FloatArray(n); color = IntArray(n); variant = IntArray(n)
        for (i in 0 until n) spawn(i, scatter = true)
    }

    private fun pick(colors: IntArray) = colors[rnd.nextInt(colors.size)]

    private fun spawn(i: Int, scatter: Boolean) {
        val w = width
        val h = height
        phase[i] = r(0f, 6.283f)
        rot[i] = r(0f, 360f)
        variant[i] = rnd.nextInt(4)
        life[i] = 0f
        when (kind) {
            Particles.SNOW -> {
                val depth = rnd.nextFloat()
                size[i] = dp(1.1f + depth * 2.6f)
                vy[i] = dp(16f + depth * 40f)
                vx[i] = dp(r(-6f, 6f))
                alpha[i] = 0.45f + depth * 0.5f
                variant[i] = if (depth > 0.86f) 1 else 0
                spin[i] = r(-40f, 40f)
                x[i] = r(0f, w); y[i] = if (scatter) r(-h * 0.05f, h) else -size[i] * 4 - r(0f, dp(30f))
            }
            Particles.RAIN -> {
                size[i] = dp(r(10f, 22f))
                vy[i] = dp(r(480f, 760f))
                vx[i] = vy[i] * 0.16f
                alpha[i] = r(0.16f, 0.34f)
                x[i] = r(-w * 0.2f, w); y[i] = if (scatter) r(0f, h) else -size[i] - r(0f, dp(80f))
            }
            Particles.HEARTS, Particles.BUBBLES, Particles.NOTES, Particles.EMBERS -> {
                when (kind) {
                    Particles.HEARTS -> { size[i] = dp(r(8f, 16f)); vy[i] = -dp(r(24f, 56f)); color[i] = pick(HEARTS) }
                    Particles.BUBBLES -> { size[i] = dp(r(3.5f, 11f)); vy[i] = -dp(r(22f, 58f)) }
                    Particles.NOTES -> { size[i] = dp(r(13f, 21f)); vy[i] = -dp(r(24f, 46f)); color[i] = if (rnd.nextFloat() < 0.4f) 0xFFFFFFFF.toInt() else if (rnd.nextBoolean()) tint else tint2 }
                    else -> { size[i] = dp(r(1.2f, 2.8f)); vy[i] = -dp(r(36f, 92f)); color[i] = pick(EMBERS) }
                }
                vx[i] = dp(r(-8f, 8f))
                spin[i] = r(-25f, 25f)
                alpha[i] = r(0.6f, 1f)
                x[i] = r(0f, w); y[i] = if (scatter) r(0f, h) else h + size[i] * 2 + r(0f, dp(40f))
            }
            Particles.CONFETTI -> {
                size[i] = dp(r(4f, 7f))
                vy[i] = dp(r(55f, 120f))
                vx[i] = dp(r(-14f, 14f))
                spin[i] = r(-260f, 260f)
                color[i] = if (rnd.nextFloat() < 0.25f) tint else pick(CONFETTI)
                alpha[i] = 0.95f
                x[i] = r(0f, w); y[i] = if (scatter) r(-h * 0.1f, h) else -dp(14f) - r(0f, dp(60f))
            }
            Particles.STARS -> {
                size[i] = dp(r(0.7f, 2.1f))
                spin[i] = r(0.6f, 2.4f)
                alpha[i] = r(0.4f, 1f)
                color[i] = pick(STARS)
                variant[i] = if (rnd.nextFloat() < 0.14f) 1 else 0
                x[i] = r(0f, w); y[i] = r(0f, h * 0.92f)
            }
            Particles.FIREFLIES -> {
                size[i] = dp(r(1.4f, 2.4f))
                spin[i] = r(0.5f, 1.4f)
                color[i] = pick(FIREFLIES)
                alpha[i] = 1f
                x[i] = r(0f, w); y[i] = r(h * 0.08f, h)
                vx[i] = dp(r(-12f, 12f)); vy[i] = dp(r(-10f, 10f))
            }
            Particles.PETALS, Particles.LEAVES -> {
                val leafKind = kind == Particles.LEAVES
                size[i] = dp(if (leafKind) r(11f, 18f) else r(8f, 13f))
                vy[i] = dp(if (leafKind) r(40f, 80f) else r(30f, 62f))
                vx[i] = dp(if (leafKind) r(-10f, 24f) else r(10f, 34f))
                spin[i] = r(-120f, 120f)
                color[i] = pick(if (leafKind) LEAVES else PETALS)
                alpha[i] = r(0.75f, 1f)
                x[i] = r(-w * 0.2f, w); y[i] = if (scatter) r(-h * 0.05f, h) else -size[i] * 2 - r(0f, dp(60f))
            }
            Particles.BATS -> {
                size[i] = dp(r(22f, 36f))
                val right = rnd.nextBoolean()
                vx[i] = dp(r(55f, 105f)) * (if (right) 1f else -1f)
                spin[i] = r(9f, 14f)
                alpha[i] = r(0.75f, 0.95f)
                x[i] = if (scatter) r(0f, w) else if (right) -size[i] * 1.5f - r(0f, dp(120f)) else w + size[i] * 1.5f + r(0f, dp(120f))
                y[i] = r(h * 0.12f, h * 0.7f)
                vy[i] = y[i]
            }
            else -> Unit
        }
    }

    /** Advances the simulation by [dt] seconds. [energy] scales the speed (about 0.4 while paused, 1 while playing). */
    fun step(dt: Float, energy: Float = 1f) {
        if (width <= 0f) return
        val t = min(dt, 0.05f) * energy
        time += t
        val w = width
        val h = height
        for (i in 0 until count) {
            when (kind) {
                Particles.SNOW -> {
                    y[i] += vy[i] * t
                    x[i] += (vx[i] + sin(time * 0.9f + phase[i]) * dp(14f) * (size[i] / dp(3f))) * t
                    rot[i] += spin[i] * t
                    if (y[i] > h + size[i] * 4) spawn(i, false)
                    if (x[i] < -dp(10f)) x[i] += w + dp(20f) else if (x[i] > w + dp(10f)) x[i] -= w + dp(20f)
                }
                Particles.RAIN -> {
                    y[i] += vy[i] * t; x[i] += vx[i] * t
                    if (y[i] > h + size[i]) spawn(i, false)
                }
                Particles.HEARTS, Particles.BUBBLES, Particles.NOTES -> {
                    y[i] += vy[i] * t
                    x[i] += (vx[i] + sin(time * 1.3f + phase[i]) * dp(16f)) * t
                    rot[i] = sin(time * 1.1f + phase[i]) * 14f
                    if (y[i] < -size[i] * 2) spawn(i, false)
                }
                Particles.EMBERS -> {
                    y[i] += vy[i] * t
                    x[i] += (vx[i] + sin(time * 2.2f + phase[i]) * dp(10f)) * t
                    if (y[i] < h * 0.15f - size[i] || y[i] < -size[i]) spawn(i, false)
                }
                Particles.CONFETTI -> {
                    y[i] += vy[i] * t
                    x[i] += (vx[i] + sin(time * 1.7f + phase[i]) * dp(20f)) * t
                    rot[i] += spin[i] * t
                    if (y[i] > h + dp(14f)) spawn(i, false)
                }
                Particles.STARS -> Unit
                Particles.FIREFLIES -> {
                    val a = time * 0.5f + phase[i]
                    x[i] += (vx[i] * cos(a) + dp(9f) * sin(a * 1.7f)) * t
                    y[i] += (vy[i] * sin(a * 0.8f) + dp(7f) * cos(a * 1.3f)) * t
                    if (x[i] < -dp(10f)) x[i] = w + dp(8f) else if (x[i] > w + dp(10f)) x[i] = -dp(8f)
                    if (y[i] < h * 0.05f) y[i] = h * 0.05f else if (y[i] > h + dp(10f)) y[i] = h * 0.3f
                }
                Particles.PETALS, Particles.LEAVES -> {
                    y[i] += vy[i] * t
                    x[i] += (vx[i] + sin(time * 1.2f + phase[i]) * dp(22f)) * t
                    rot[i] += spin[i] * t
                    if (y[i] > h + size[i] * 2 || x[i] > w + size[i] * 3) spawn(i, false)
                }
                Particles.BATS -> {
                    x[i] += vx[i] * t
                    y[i] = vy[i] + sin(time * 2.1f + phase[i]) * dp(12f)
                    if ((vx[i] > 0 && x[i] > w + size[i] * 1.6f) || (vx[i] < 0 && x[i] < -size[i] * 1.6f)) spawn(i, false)
                }
                else -> Unit
            }
        }
        if (kind == Particles.FIREWORKS) stepFireworks(t)
        if (kind == Particles.STARS) {
            nextShoot -= t
            if (shootT >= 0f) {
                shootT += t
                if (shootT > 0.9f) shootT = -1f
            } else if (nextShoot <= 0f) {
                shootT = 0f
                shootX = r(w * 0.25f, w * 1.05f)
                shootY = r(0f, h * 0.35f)
                nextShoot = r(3.5f, 8f) / amount.coerceAtLeast(0.5f)
            }
        }
    }

    private fun stepFireworks(t: Float) {
        val w = width
        val h = height
        nextBurst -= t
        if (nextBurst <= 0f) {
            nextBurst = r(0.9f, 2.2f) / amount.coerceAtLeast(0.4f)
            val bx = r(w * 0.15f, w * 0.85f)
            val by = r(h * 0.12f, h * 0.45f)
            val c1 = if (rnd.nextFloat() < 0.3f) tint else pick(CONFETTI)
            val c2 = if (rnd.nextFloat() < 0.5f) 0xFFFFF3C4.toInt() else c1
            var made = 0
            for (k in 0 until sparkMax) {
                if (slife[k] > 0f) continue
                val angle = (made.toFloat() / SPARKS) * 2f * PI.toFloat() + r(-0.08f, 0.08f)
                val speed = dp(r(70f, 150f)) * (min(w, h) / dp(360f)).coerceIn(0.45f, 1.3f)
                sx[k] = bx; sy[k] = by
                svx[k] = cos(angle) * speed; svy[k] = sin(angle) * speed
                slife[k] = r(1.0f, 1.5f)
                scolor[k] = if (made % 3 == 0) c2 else c1
                made++
                if (made >= SPARKS) break
            }
            for (f in 0 until 4) if (flashLife[f] <= 0f) {
                flashX[f] = bx; flashY[f] = by; flashLife[f] = 0.35f; flashColor[f] = c1
                break
            }
        }
        val drag = 1f - 1.6f * t
        for (k in 0 until sparkMax) {
            if (slife[k] <= 0f) continue
            slife[k] -= t
            svx[k] *= drag; svy[k] = svy[k] * drag + dp(70f) * t
            sx[k] += svx[k] * t; sy[k] += svy[k] * t
        }
        for (f in 0 until 4) if (flashLife[f] > 0f) flashLife[f] -= t
    }

    /** Draws the current frame. Call [resize] first. */
    fun draw(canvas: Canvas) {
        if (width <= 0f) return
        when (kind) {
            Particles.SNOW -> drawSnow(canvas)
            Particles.RAIN -> drawRain(canvas)
            Particles.HEARTS -> drawShapes(canvas, heart, fadeTop = true)
            Particles.CONFETTI -> drawConfetti(canvas)
            Particles.STARS -> drawStars(canvas)
            Particles.BUBBLES -> drawBubbles(canvas)
            Particles.FIREFLIES -> drawFireflies(canvas)
            Particles.PETALS -> drawShapes(canvas, petal, fadeTop = false)
            Particles.LEAVES -> drawLeaves(canvas)
            Particles.EMBERS -> drawEmbers(canvas)
            Particles.NOTES -> drawNotes(canvas)
            Particles.BATS -> drawBats(canvas)
            Particles.FIREWORKS -> drawFireworks(canvas)
            Particles.OFF, Particles.SEASONAL -> Unit
        }
    }

    private fun withAlpha(color: Int, a: Float): Int =
        (((color ushr 24) * a.coerceIn(0f, 1f)).toInt() shl 24) or (color and 0xFFFFFF)

    private fun drawSnow(c: Canvas) {
        for (i in 0 until count) {
            if (variant[i] == 1) {
                // The nearest flakes are drawn as six-armed crystals.
                stroke.color = withAlpha(0xFFFFFFFF.toInt(), alpha[i])
                stroke.strokeWidth = dp(0.9f)
                val arm = size[i] * 1.9f
                c.save()
                c.translate(x[i], y[i]); c.rotate(rot[i])
                for (k in 0 until 3) {
                    c.drawLine(-arm, 0f, arm, 0f, stroke)
                    c.drawLine(arm * 0.55f, 0f, arm * 0.8f, -arm * 0.22f, stroke)
                    c.drawLine(arm * 0.55f, 0f, arm * 0.8f, arm * 0.22f, stroke)
                    c.drawLine(-arm * 0.55f, 0f, -arm * 0.8f, -arm * 0.22f, stroke)
                    c.drawLine(-arm * 0.55f, 0f, -arm * 0.8f, arm * 0.22f, stroke)
                    c.rotate(60f)
                }
                c.restore()
            } else {
                fill.color = withAlpha(0xFFFFFFFF.toInt(), alpha[i] * 0.35f)
                c.drawCircle(x[i], y[i], size[i] * 1.7f, fill)
                fill.color = withAlpha(0xFFFFFFFF.toInt(), alpha[i])
                c.drawCircle(x[i], y[i], size[i], fill)
            }
        }
    }

    private fun drawRain(c: Canvas) {
        stroke.strokeWidth = dp(1.1f)
        for (i in 0 until count) {
            stroke.color = withAlpha(0xFFCFE4FF.toInt(), alpha[i])
            val len = size[i]
            c.drawLine(x[i], y[i], x[i] - len * 0.16f, y[i] - len, stroke)
        }
    }

    private fun drawShapes(c: Canvas, shape: Path, fadeTop: Boolean) {
        for (i in 0 until count) {
            var a = alpha[i]
            if (fadeTop) a *= (y[i] / (height * 0.3f)).coerceIn(0f, 1f)
            if (a <= 0.01f) continue
            fill.color = withAlpha(color[i], a)
            c.save()
            c.translate(x[i], y[i]); c.rotate(rot[i])
            val flip = if (kind == Particles.PETALS) 0.35f + 0.65f * abs(cos(time * 1.6f + phase[i])) else 1f
            c.scale(size[i] * flip, size[i])
            c.drawPath(shape, fill)
            c.restore()
        }
    }

    private fun drawLeaves(c: Canvas) {
        for (i in 0 until count) {
            fill.color = withAlpha(color[i], alpha[i])
            c.save()
            c.translate(x[i], y[i]); c.rotate(rot[i])
            val flip = 0.3f + 0.7f * abs(cos(time * 1.3f + phase[i]))
            c.scale(size[i] * flip, size[i])
            c.drawPath(leaf, fill)
            stroke.color = withAlpha(0xFF3B1F0E.toInt(), alpha[i] * 0.5f)
            stroke.strokeWidth = 0.05f
            c.drawLine(0f, -0.42f, 0f, 0.62f, stroke)
            c.restore()
        }
    }

    private fun drawConfetti(c: Canvas) {
        for (i in 0 until count) {
            fill.color = color[i]
            val flip = cos(time * 5f + phase[i])
            c.save()
            c.translate(x[i], y[i]); c.rotate(rot[i])
            val hw = size[i] * 0.5f * max(0.15f, abs(flip))
            rect.set(-hw, -size[i] * 0.8f, hw, size[i] * 0.8f)
            if (variant[i] == 0) c.drawOval(rect, fill) else c.drawRect(rect, fill)
            c.restore()
        }
    }

    private fun drawStars(c: Canvas) {
        for (i in 0 until count) {
            val tw = abs(sin(time * spin[i] + phase[i]))
            val a = alpha[i] * (0.25f + 0.75f * tw * tw * tw)
            fill.color = withAlpha(color[i], a)
            c.drawCircle(x[i], y[i], size[i], fill)
            if (variant[i] == 1) {
                // Bright stars get a four-pointed sparkle.
                stroke.color = withAlpha(color[i], a * 0.8f)
                stroke.strokeWidth = dp(0.7f)
                val arm = size[i] * (2.5f + 2.5f * tw)
                c.drawLine(x[i] - arm, y[i], x[i] + arm, y[i], stroke)
                c.drawLine(x[i], y[i] - arm, x[i], y[i] + arm, stroke)
            }
        }
        if (shootT >= 0f) {
            val p = shootT / 0.9f
            val headX = shootX - p * dp(220f)
            val headY = shootY + p * dp(110f)
            val fade = sin(p * PI.toFloat())
            val tail = dp(70f)
            for (k in 0 until 6) {
                val f = k / 6f
                stroke.color = withAlpha(0xFFFFFFFF.toInt(), fade * (1f - f) * 0.85f)
                stroke.strokeWidth = dp(1.8f * (1f - f) + 0.4f)
                c.drawLine(headX + tail * f * 0.894f, headY - tail * f * 0.447f, headX + tail * (f + 1f / 6f) * 0.894f, headY - tail * (f + 1f / 6f) * 0.447f, stroke)
            }
        }
    }

    private fun drawBubbles(c: Canvas) {
        stroke.strokeWidth = dp(1f)
        for (i in 0 until count) {
            val a = alpha[i] * (y[i] / (height * 0.2f)).coerceIn(0f, 1f)
            if (a <= 0.01f) continue
            val wob = 1f + 0.06f * sin(time * 4f + phase[i])
            rect.set(x[i] - size[i] * wob, y[i] - size[i] / wob, x[i] + size[i] * wob, y[i] + size[i] / wob)
            fill.color = withAlpha(0x33BFE9FF, a)
            c.drawOval(rect, fill)
            stroke.color = withAlpha(0xFFE6F7FF.toInt(), a * 0.7f)
            c.drawOval(rect, stroke)
            fill.color = withAlpha(0xFFFFFFFF.toInt(), a * 0.85f)
            c.drawCircle(x[i] - size[i] * 0.38f, y[i] - size[i] * 0.38f, size[i] * 0.2f, fill)
        }
    }

    private fun drawFireflies(c: Canvas) {
        for (i in 0 until count) {
            val pulse = 0.5f + 0.5f * sin(time * 2f * spin[i] + phase[i])
            val glow = pulse * pulse
            fill.color = withAlpha(color[i], 0.10f * glow)
            c.drawCircle(x[i], y[i], size[i] * 6f, fill)
            fill.color = withAlpha(color[i], 0.22f * glow)
            c.drawCircle(x[i], y[i], size[i] * 3f, fill)
            fill.color = withAlpha(color[i], 0.35f + 0.65f * glow)
            c.drawCircle(x[i], y[i], size[i], fill)
        }
    }

    private fun drawEmbers(c: Canvas) {
        val top = height * 0.15f
        for (i in 0 until count) {
            val flicker = 0.6f + 0.4f * sin(time * 9f + phase[i] * 3f)
            val rise = ((y[i] - top) / (height - top)).coerceIn(0f, 1f)
            val a = alpha[i] * flicker * rise
            fill.color = withAlpha(color[i], a * 0.25f)
            c.drawCircle(x[i], y[i], size[i] * 3f, fill)
            fill.color = withAlpha(color[i], a)
            c.drawCircle(x[i], y[i], size[i], fill)
        }
    }

    private fun drawNotes(c: Canvas) {
        for (i in 0 until count) {
            val a = alpha[i] * (y[i] / (height * 0.3f)).coerceIn(0f, 1f)
            if (a <= 0.01f) continue
            fill.color = withAlpha(color[i], a)
            stroke.color = withAlpha(color[i], a)
            c.save()
            c.translate(x[i], y[i]); c.rotate(rot[i])
            val s = size[i]
            stroke.strokeWidth = s * 0.09f
            if (variant[i] % 2 == 0) {
                // An eighth note: head, stem and flag.
                c.save(); c.rotate(-20f, -s * 0.12f, s * 0.32f)
                rect.set(-s * 0.32f, s * 0.2f, s * 0.08f, s * 0.46f); c.drawOval(rect, fill)
                c.restore()
                c.drawLine(s * 0.05f, s * 0.3f, s * 0.05f, -s * 0.45f, stroke)
                c.drawLine(s * 0.05f, -s * 0.45f, s * 0.32f, -s * 0.18f, stroke)
            } else {
                // Two beamed notes.
                for (k in 0..1) {
                    val ox = k * s * 0.5f - s * 0.28f
                    c.save(); c.rotate(-20f, ox - s * 0.1f, s * 0.34f)
                    rect.set(ox - s * 0.28f, s * 0.24f, ox + s * 0.06f, s * 0.46f); c.drawOval(rect, fill)
                    c.restore()
                    c.drawLine(ox + s * 0.04f, s * 0.32f, ox + s * 0.04f, -s * 0.4f, stroke)
                }
                stroke.strokeWidth = s * 0.14f
                c.drawLine(-s * 0.24f, -s * 0.4f, s * 0.26f, -s * 0.48f, stroke)
            }
            c.restore()
        }
    }

    private fun drawBats(c: Canvas) {
        for (i in 0 until count) {
            val flap = 0.3f + 0.7f * abs(sin(time * spin[i] + phase[i]))
            c.save()
            c.translate(x[i], y[i])
            c.scale(size[i] * (if (vx[i] < 0) -1f else 1f), size[i] * flap)
            fill.color = withAlpha(0xFF6E5A86.toInt(), alpha[i])
            c.drawPath(bat, fill)
            c.restore()
            // The eyes are drawn unscaled so they stay round while the wings beat.
            fill.color = withAlpha(0xFFFFB347.toInt(), alpha[i])
            val dir = if (vx[i] < 0) -1f else 1f
            c.drawCircle(x[i] + dir * size[i] * 0.04f - size[i] * 0.03f, y[i] - size[i] * 0.05f * flap, dp(0.9f), fill)
            c.drawCircle(x[i] + dir * size[i] * 0.04f + size[i] * 0.03f, y[i] - size[i] * 0.05f * flap, dp(0.9f), fill)
        }
    }

    private fun drawFireworks(c: Canvas) {
        for (f in 0 until 4) if (flashLife[f] > 0f) {
            val p = flashLife[f] / 0.35f
            fill.color = withAlpha(flashColor[f], 0.35f * p)
            c.drawCircle(flashX[f], flashY[f], dp(26f) * (1.4f - p), fill)
        }
        stroke.strokeWidth = dp(1.6f)
        for (k in 0 until sparkMax) {
            if (slife[k] <= 0f) continue
            val a = (slife[k] / 0.8f).coerceIn(0f, 1f)
            stroke.color = withAlpha(scolor[k], a)
            c.drawLine(sx[k] - svx[k] * 0.05f, sy[k] - svy[k] * 0.05f, sx[k], sy[k], stroke)
            fill.color = withAlpha(0xFFFFFFFF.toInt(), a * 0.8f)
            c.drawCircle(sx[k], sy[k], dp(0.9f), fill)
        }
    }

    private fun buildShapes() {
        // Unit shapes centred on the origin, about one unit across; they are scaled when drawn.
        heart.reset()
        heart.moveTo(0f, 0.36f)
        heart.cubicTo(-0.55f, 0.02f, -0.36f, -0.52f, 0f, -0.24f)
        heart.cubicTo(0.36f, -0.52f, 0.55f, 0.02f, 0f, 0.36f)
        heart.close()

        petal.reset()
        petal.moveTo(0f, -0.5f)
        petal.cubicTo(0.38f, -0.32f, 0.32f, 0.3f, 0f, 0.5f)
        petal.cubicTo(-0.32f, 0.3f, -0.38f, -0.32f, 0f, -0.5f)
        petal.close()

        leaf.reset()
        leaf.moveTo(0f, -0.5f)
        leaf.quadTo(0.48f, -0.08f, 0f, 0.5f)
        leaf.quadTo(-0.48f, -0.08f, 0f, -0.5f)
        leaf.close()

        bat.reset()
        bat.moveTo(0f, -0.06f)
        bat.lineTo(0.06f, -0.16f)
        bat.lineTo(0.08f, -0.06f)
        bat.cubicTo(0.2f, -0.2f, 0.36f, -0.24f, 0.5f, -0.12f)
        bat.lineTo(0.44f, 0.02f)
        bat.quadTo(0.38f, -0.03f, 0.32f, 0.04f)
        bat.quadTo(0.25f, -0.01f, 0.19f, 0.07f)
        bat.quadTo(0.13f, 0.02f, 0.06f, 0.1f)
        bat.lineTo(0f, 0.14f)
        bat.lineTo(-0.06f, 0.1f)
        bat.quadTo(-0.13f, 0.02f, -0.19f, 0.07f)
        bat.quadTo(-0.25f, -0.01f, -0.32f, 0.04f)
        bat.quadTo(-0.38f, -0.03f, -0.44f, 0.02f)
        bat.lineTo(-0.5f, -0.12f)
        bat.cubicTo(-0.36f, -0.24f, -0.2f, -0.2f, -0.08f, -0.06f)
        bat.lineTo(-0.06f, -0.16f)
        bat.close()
    }

    companion object {
        private const val SPARKS = 26
        private val HEARTS = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF8FAB.toInt(), 0xFFFFB3C6.toInt(), 0xFFE5383B.toInt())
        private val CONFETTI = intArrayOf(0xFFFFD166.toInt(), 0xFF06D6A0.toInt(), 0xFF4CC9F0.toInt(), 0xFFEF476F.toInt(), 0xFF9B5DE5.toInt(), 0xFFFF9F1C.toInt())
        private val PETALS = intArrayOf(0xFFFFC2D6.toInt(), 0xFFFFB0CB.toInt(), 0xFFFFD9E6.toInt(), 0xFFF7A1C4.toInt())
        private val LEAVES = intArrayOf(0xFFE76F2A.toInt(), 0xFFC8423B.toInt(), 0xFFE9B44C.toInt(), 0xFFB5651D.toInt(), 0xFFD4A017.toInt())
        private val EMBERS = intArrayOf(0xFFFFB347.toInt(), 0xFFFF7B25.toInt(), 0xFFFFD580.toInt())
        private val FIREFLIES = intArrayOf(0xFFE6FF7A.toInt(), 0xFFFFE58A.toInt())
        private val STARS = intArrayOf(0xFFFFFFFF.toInt(), 0xFFDDE8FF.toInt(), 0xFFFFF1D6.toInt())

        /** Brightness-weighted distance used to pick readable glyph colours. */
        fun luminance(color: Int): Float {
            val r = ((color shr 16) and 255) / 255f
            val g = ((color shr 8) and 255) / 255f
            val b = (color and 255) / 255f
            return sqrt(0.299f * r * r + 0.587f * g * g + 0.114f * b * b)
        }
    }
}
