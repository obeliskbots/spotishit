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
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.FRAME_STEP_MS
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** How far a decoration hangs down at any moment. Nothing of it is drawn below that. */
internal val Decor.reach: Dp
    get() = when (this) {
        Decor.STAGE, Decor.COBWEB -> 124.dp
        Decor.ICICLES -> 94.dp
        Decor.LIGHTS, Decor.TINSEL, Decor.BUNTING, Decor.HOLLY, Decor.HEARTS, Decor.LEAVES, Decor.NOTES -> 38.dp
        else -> 74.dp
    }

/** How far below the wire a tap in the Customize editor opens the effects: over most of what hangs there. */
internal val Decor.editedReach: Dp
    get() = if (this == Decor.NONE) 22.dp else reach.coerceAtMost(56.dp)

/**
 * Draws the decorations that hang along the top of the screen and the snow that settles on the
 * mini player. Everything is drawn with preallocated paints and paths on an Android [Canvas];
 * shapes that only depend on the screen size are built once and kept between frames, and most
 * decorations move slowly enough to be drawn at half the rate of the shared steps.
 */
class VibeDecor(private val density: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val oval = RectF()

    private fun dp(v: Float) = v * density

    /**
     * Milliseconds between frames for [decor] on its own. Glints travel along the tinsel, and wings,
     * beams and records move quickly; everything else only sways or slowly changes its brightness,
     * which looks the same at half the frame rate.
     */
    fun frameMs(decor: Decor): Long = when (decor) {
        Decor.TINSEL, Decor.BUTTERFLIES, Decor.STAGE, Decor.RECORDS -> FRAME_STEP_MS
        else -> 2 * FRAME_STEP_MS
    }

    /**
     * Draws [decor] across a screen [width] wide, hanging from [top] (the bottom of the status
     * bar). [time] is in seconds; [accent] and [highlight] are the theme colours.
     */
    fun draw(canvas: Canvas, decor: Decor, width: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        when (decor) {
            Decor.NONE, Decor.SEASONAL -> Unit
            Decor.LIGHTS -> lights(canvas, width, top, time)
            Decor.BAUBLES -> baubles(canvas, width, top, time, accent)
            Decor.ICICLES -> icicles(canvas, width, top, time)
            Decor.SNOWFLAKES -> snowflakes(canvas, width, top, time)
            Decor.STARS -> stars(canvas, width, top, time)
            Decor.TINSEL -> tinsel(canvas, width, top, time)
            Decor.BUNTING -> bunting(canvas, width, top, time, accent, highlight)
            Decor.DISCO -> discoBalls(canvas, width, top, time)
            Decor.LANTERNS -> lanterns(canvas, width, top, time, highlight)
            Decor.HEARTS -> hearts(canvas, width, top, time, accent, highlight)
            Decor.BLOSSOM -> blossom(canvas, width, top, time)
            Decor.LEAVES -> leaves(canvas, width, top, time)
            Decor.COBWEB -> cobweb(canvas, width, top, time)
            Decor.BATS -> bats(canvas, width, top, time)
            Decor.PUMPKINS -> pumpkins(canvas, width, top, time)
            Decor.MOON -> moon(canvas, width, top, time, accent)
            Decor.CLOUDS -> clouds(canvas, width, top, time)
            Decor.JELLYFISH -> jellyfish(canvas, width, top, time, accent, highlight)
            Decor.JARS -> jars(canvas, width, top, time)
            Decor.NOTES -> notes(canvas, width, top, time, accent, highlight)
            Decor.WISTERIA, Decor.ROSES, Decor.DAISIES, Decor.IVY, Decor.LEMONS, Decor.MARIGOLDS, Decor.TROPICAL, Decor.BUTTERFLIES, Decor.CRANES,
            Decor.CANDLES, Decor.AURORA, Decor.CRYSTALS, Decor.PLANETS, Decor.STAGE, Decor.RECORDS, Decor.DREAMCATCHERS,
            Decor.CHERRY, Decor.SUNFLOWERS, Decor.ORCHIDS, Decor.MAPLE, Decor.HOLLY, Decor.NEON, Decor.UMBRELLAS, Decor.GARDENS, Decor.BALLOONS -> {
                // These are drawn in dp.
                canvas.save()
                canvas.scale(density, density)
                drawPictures(canvas, decor, width / density, top / density, time, accent, highlight)
                canvas.restore()
            }
        }
    }

    private val sprites = Sprites(density)
    private val garden = VibeGarden(sprites)
    private val mobiles = VibeMobiles(sprites)
    private val bouquet = VibeBouquet(sprites, garden)
    private val street = VibeStreet(sprites)

    private fun drawPictures(canvas: Canvas, decor: Decor, w: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        when (decor) {
            Decor.WISTERIA -> garden.wisteria(canvas, w, top, time)
            Decor.ROSES -> garden.roses(canvas, w, top, time)
            Decor.DAISIES -> garden.daisies(canvas, w, top, time)
            Decor.IVY -> garden.ivy(canvas, w, top, time)
            Decor.LEMONS -> garden.lemons(canvas, w, top, time)
            Decor.MARIGOLDS -> garden.marigolds(canvas, w, top, time)
            Decor.TROPICAL -> garden.tropical(canvas, w, top, time)
            Decor.BUTTERFLIES -> garden.butterflies(canvas, w, top, time)
            Decor.CRANES -> mobiles.paperCranes(canvas, w, top, time)
            Decor.CANDLES -> mobiles.floatingCandles(canvas, w, top, time)
            Decor.AURORA -> mobiles.northernLights(canvas, w, top, time)
            Decor.CRYSTALS -> mobiles.crystals(canvas, w, top, time)
            Decor.PLANETS -> mobiles.planetMobile(canvas, w, top, time)
            Decor.STAGE -> mobiles.stageLights(canvas, w, top, time, accent, highlight)
            Decor.RECORDS -> mobiles.records(canvas, w, top, time)
            Decor.DREAMCATCHERS -> mobiles.dreamcatchers(canvas, w, top, time)
            Decor.CHERRY -> bouquet.weepingCherry(canvas, w, top, time)
            Decor.SUNFLOWERS -> bouquet.sunflowers(canvas, w, top, time)
            Decor.ORCHIDS -> bouquet.orchids(canvas, w, top, time)
            Decor.MAPLE -> bouquet.maple(canvas, w, top, time)
            Decor.HOLLY -> bouquet.holly(canvas, w, top, time)
            Decor.NEON -> street.neon(canvas, w, top, time)
            Decor.UMBRELLAS -> street.umbrellas(canvas, w, top, time)
            Decor.GARDENS -> street.glassGardens(canvas, w, top, time)
            Decor.BALLOONS -> street.hotAirBalloons(canvas, w, top, time)
            else -> Unit
        }
    }

    // -----------------------------------------------------------------------------------------
    // Shared helpers
    // -----------------------------------------------------------------------------------------

    /** Height of the wire at [x] for strings that sag between hooks [span] apart. */
    private fun sag(x: Float, span: Float, depth: Float): Float {
        if (span <= 0f) return 0f
        val u = ((x % span) + span) % span / span
        val k = 2f * u - 1f
        return depth * (1f - k * k)
    }

    /**
     * The shape of the wire as a picture, kept between frames because it only changes with the screen
     * size. A line would be worked out and handed to the graphics processor again for every frame.
     */
    private var wirePicture: Bitmap? = null
    private var wireKey = 0f

    private fun wire(canvas: Canvas, width: Float, top: Float, span: Float, depth: Float, color: Int, stroke: Float) {
        if (width < 1f) return
        val above = floor(top - stroke)
        val key = width * 31f + top * 7f + span * 3f + depth + stroke * 17f
        val picture = wirePicture?.takeIf { key == wireKey } ?: run {
            wireKey = key
            path.reset()
            var x = -span * 0.5f
            path.moveTo(x, top + sag(x, span, depth))
            while (x < width + span) {
                x += dp(4f)
                path.lineTo(x, top + sag(x, span, depth))
            }
            line.color = -1
            line.strokeWidth = stroke
            Bitmap.createBitmap(ceil(width).toInt(), ceil(top + depth + stroke - above).toInt(), Bitmap.Config.ALPHA_8).also {
                val drawn = Canvas(it)
                drawn.translate(0f, -above)
                drawn.drawPath(path, line)
                wirePicture = it
            }
        }
        fill.color = color
        canvas.drawBitmap(picture, 0f, above, fill)
    }

    /**
     * Hangs one item every [gap] on a thread from [top], or from a wire sagging between hooks
     * [span] apart when [span] is above zero. Each thread swings gently around its hook by up
     * to [amp] degrees. [item] draws item number i with the canvas moved to the thread's end.
     */
    private inline fun hang(
        canvas: Canvas, width: Float, top: Float, time: Float, gap: Float, minLen: Float, maxLen: Float,
        amp: Float, thread: Int, span: Float, depth: Float, item: (Int) -> Unit,
    ) {
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            val len = minLen + (maxLen - minLen) * LENGTHS[i % LENGTHS.size]
            val angle = sin(time * (0.8f + 0.3f * rand(i, 3)) + i * 1.7f) * amp
            canvas.save()
            canvas.translate(x, top + sag(x, span, depth))
            canvas.rotate(angle)
            line.color = thread
            line.strokeWidth = dp(0.9f)
            if (len > 0f) canvas.drawLine(0f, 0f, 0f, len, line)
            canvas.translate(0f, len)
            item(i)
            canvas.restore()
            x += gap
            i++
        }
    }

    /** A small four-pointed sparkle of [size] at ([x], [y]) with [alpha]. */
    private fun sparkle(canvas: Canvas, x: Float, y: Float, size: Float, alpha: Float) {
        if (alpha <= 0.02f || size <= 0f) return
        line.color = withAlpha(0xFFFFFFFF.toInt(), alpha)
        line.strokeWidth = dp(1f)
        canvas.drawLine(x - size, y, x + size, y, line)
        canvas.drawLine(x, y - size, x, y + size, line)
        fill.color = withAlpha(0xFFFFFFFF.toInt(), alpha)
        canvas.drawCircle(x, y, dp(1f), fill)
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** One radial fade per glow colour, made for a radius of 1 and scaled when drawn. */
    private val glowShaders = HashMap<Int, RadialGradient>()

    /** A soft glow of [radius] that fades out to nothing, which is cheaper than a blur. */
    private fun glow(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int, strength: Float) {
        if (radius <= 0f || strength <= 0.01f) return
        if (glowShaders.size > 24) glowShaders.clear()
        glowPaint.shader = glowShaders.getOrPut(color) {
            RadialGradient(
                0f, 0f, 1f,
                intArrayOf(withAlpha(color, 0.38f), withAlpha(color, 0.14f), withAlpha(color, 0f)),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        glowPaint.alpha = (255 * strength.coerceIn(0f, 1f)).toInt()
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(radius, radius)
        canvas.drawCircle(0f, 0f, 1f, glowPaint)
        canvas.restore()
    }

    /** A five-pointed star with an outer radius of 1, centred on the origin. */
    private val starPath = Path().apply {
        for (k in 0 until 10) {
            val r = if (k % 2 == 0) 1f else 0.45f
            val a = (-PI / 2 + k * PI / 5).toFloat()
            if (k == 0) moveTo(cos(a) * r, sin(a) * r) else lineTo(cos(a) * r, sin(a) * r)
        }
        close()
    }

    /** A heart 1 wide and 1 tall whose top is at the origin. */
    private val heartPath = Path().apply {
        moveTo(0f, 0.28f)
        cubicTo(-0.06f, 0.02f, -0.5f, -0.02f, -0.5f, 0.3f)
        cubicTo(-0.5f, 0.58f, -0.16f, 0.74f, 0f, 1f)
        cubicTo(0.16f, 0.74f, 0.5f, 0.58f, 0.5f, 0.3f)
        cubicTo(0.5f, -0.02f, 0.06f, 0.02f, 0f, 0.28f)
        close()
    }

    /** A leaf 1 long, pointed at both ends, hanging down from the origin. */
    private val leafPath = Path().apply {
        moveTo(0f, 0f)
        quadTo(0.5f, 0.42f, 0f, 1f)
        quadTo(-0.5f, 0.42f, 0f, 0f)
        close()
    }

    private fun star(canvas: Canvas, radius: Float, color: Int, turn: Float) {
        canvas.save()
        canvas.rotate(turn)
        canvas.scale(radius, radius)
        fill.color = color
        canvas.drawPath(starPath, fill)
        canvas.restore()
    }

    // -----------------------------------------------------------------------------------------
    // Fairy lights, party flags and the cobweb
    // -----------------------------------------------------------------------------------------

    private val bulbs = VibeBulbs(density)
    private var bulbsKey = 0f

    private fun lights(canvas: Canvas, width: Float, top: Float, time: Float) {
        val span = max(dp(96f), width / 4f)
        val depth = dp(9f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xE6223A2B.toInt(), dp(1.4f))
        val key = width * 31f + y0
        if (key != bulbsKey) {
            bulbsKey = key
            val gap = dp(26f)
            bulbs.hang(ceil(width / gap - 0.5f).toInt()) { i, place ->
                val x = gap * (i + 0.5f)
                // The bulb hangs along the local slope of the wire.
                val slope = (sag(x + 1f, span, depth) - sag(x - 1f, span, depth)) / 2f
                place(x, y0 + sag(x, span, depth), atan2(slope, 1f))
            }
        }
        bulbs.draw(canvas) { i, part ->
            val color = BULBS[i % BULBS.size]
            // Bulbs fade in and out one after another, like a chasing string of lights.
            val wave = 0.5f + 0.5f * sin(time * 2.4f - i * 0.9f)
            val glow = 0.35f + 0.65f * wave
            when (part) {
                VibeBulbs.HALO -> withAlpha(color, 0.18f * glow)
                VibeBulbs.GLOW -> withAlpha(color, 0.32f * glow)
                VibeBulbs.GLASS -> withAlpha(color, 0.55f + 0.45f * glow)
                VibeBulbs.SHINE -> withAlpha(0xFFFFFFFF.toInt(), 0.5f * glow)
                else -> 0xFF3A4A40.toInt()
            }
        }
    }

    private fun bunting(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        val span = max(dp(120f), width / 3f)
        val depth = dp(12f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xCCFFFFFF.toInt(), dp(1f))
        val colors = intArrayOf(accent, highlight, 0xFFFFD166.toInt(), 0xFF06D6A0.toInt(), 0xFF4CC9F0.toInt())
        val gap = dp(24f)
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            val y = y0 + sag(x, span, depth)
            val swing = sin(time * 1.6f + i * 0.8f) * 6f
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(swing)
            path.reset()
            path.moveTo(-dp(8f), 0f)
            path.lineTo(dp(8f), 0f)
            path.lineTo(0f, dp(17f))
            path.close()
            fill.color = withAlpha(colors[i % colors.size], 0.92f)
            canvas.drawPath(path, fill)
            fill.color = 0x22000000
            path.reset()
            path.moveTo(0f, 0f)
            path.lineTo(dp(8f), 0f)
            path.lineTo(0f, dp(17f))
            path.close()
            canvas.drawPath(path, fill)
            canvas.restore()
            x += gap
            i++
        }
    }

    private fun cobweb(canvas: Canvas, width: Float, top: Float, time: Float) {
        val cx = width
        val cy = top
        val radius = dp(118f)
        val spokes = 7
        line.color = 0x40FFFFFF
        line.strokeWidth = dp(0.8f)
        // Spokes run from the top-right corner into the screen.
        for (s in 0..spokes) {
            val a = (PI / 2.0 + s * (PI / 2.0) / spokes).toFloat()
            canvas.drawLine(cx, cy, cx + cos(a) * radius, cy + sin(a) * radius, line)
        }
        // Threads between neighbouring spokes sag a little towards the corner.
        line.color = 0x33FFFFFF
        for (ring in 1..5) {
            val rr = radius * ring / 5.6f
            path.reset()
            for (s in 0..spokes) {
                val a = (PI / 2.0 + s * (PI / 2.0) / spokes).toFloat()
                val px = cx + cos(a) * rr
                val py = cy + sin(a) * rr
                if (s == 0) path.moveTo(px, py) else {
                    val mid = (PI / 2.0 + (s - 0.5) * (PI / 2.0) / spokes).toFloat()
                    path.quadTo(cx + cos(mid) * rr * 0.9f, cy + sin(mid) * rr * 0.9f, px, py)
                }
            }
            canvas.drawPath(path, line)
        }
        // A small spider bobs on its own thread.
        val sx = cx - radius * 0.52f
        val drop = dp(78f) + sin(time * 0.9f) * dp(16f)
        line.color = 0x55FFFFFF
        line.strokeWidth = dp(0.7f)
        canvas.drawLine(sx, cy, sx, cy + drop, line)
        val sy = cy + drop + dp(4f)
        line.color = 0xFF1A141F.toInt()
        line.strokeWidth = dp(1.1f)
        for (k in 0..3) {
            val spread = dp(3f + k * 1.4f)
            val bend = sin(time * 6f + k) * dp(0.8f)
            canvas.drawLine(sx, sy, sx - spread - dp(2f), sy - dp(3f) + k * dp(2.2f) + bend, line)
            canvas.drawLine(sx, sy, sx + spread + dp(2f), sy - dp(3f) + k * dp(2.2f) - bend, line)
        }
        fill.color = 0xFF1A141F.toInt()
        canvas.drawCircle(sx, sy, dp(4f), fill)
        line.color = 0x66FFFFFF
        line.strokeWidth = dp(0.6f)
        canvas.drawCircle(sx, sy, dp(4f), line)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(sx - dp(1.3f), sy + dp(1f), dp(0.8f), fill)
        canvas.drawCircle(sx + dp(1.3f), sy + dp(1f), dp(0.8f), fill)
    }


    // -----------------------------------------------------------------------------------------
    // Christmas and winter
    // -----------------------------------------------------------------------------------------

    /** Pine needles along the garland, kept between frames. */
    private var pineKey = 0f
    private var pineDark = FloatArray(0)
    private var pineLight = FloatArray(0)

    /** A pine garland: a thick green rope with needles sticking out on both sides. */
    private fun pine(canvas: Canvas, width: Float, top: Float, span: Float, depth: Float) {
        wire(canvas, width, top, span, depth, 0xFF1D4A2A.toInt(), dp(4.5f))
        val key = width * 17f + top * 5f + span
        if (key != pineKey) {
            pineKey = key
            val dark = ArrayList<Float>()
            val light = ArrayList<Float>()
            var x = -dp(2f)
            var k = 0
            while (x < width + dp(4f)) {
                val y = top + sag(x, span, depth)
                for (side in 0..1) {
                    val a = (if (side == 0) -2.2f else 0.95f) + (rand(k, 41 + side) - 0.5f) * 1.1f
                    val len = dp(4.5f + 2.5f * rand(k, 43 + side))
                    val out = if ((k + side) % 2 == 0) dark else light
                    out += x; out += y; out += x + cos(a) * len; out += y + sin(a) * len
                }
                x += dp(2.4f)
                k++
            }
            pineDark = dark.toFloatArray()
            pineLight = light.toFloatArray()
        }
        line.strokeWidth = dp(1.3f)
        line.color = 0xFF2E7D46.toInt()
        canvas.drawLines(pineDark, line)
        line.color = 0xFF45A862.toInt()
        canvas.drawLines(pineLight, line)
    }

    private fun baubles(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int) {
        val span = max(dp(120f), width / 3f)
        val depth = dp(8f)
        val y0 = top + dp(1f)
        pine(canvas, width, y0, span, depth)
        hang(canvas, width, y0 + dp(2f), time, dp(40f), dp(2f), dp(12f), 4f, 0xCCE8C766.toInt(), span, depth) { i ->
            val r = dp(5.5f + 2f * rand(i, 5))
            val color = if (i % 7 == 6) accent else BAUBLES[i % BAUBLES.size]
            fill.color = 0xFFC9A646.toInt()
            canvas.drawRect(-dp(2f), 0f, dp(2f), dp(3f), fill)
            val cy = dp(2.6f) + r
            fill.color = darker(color, 0.6f)
            canvas.drawCircle(0f, cy, r, fill)
            fill.color = color
            canvas.drawCircle(-r * 0.1f, cy - r * 0.1f, r * 0.86f, fill)
            if (i % 3 == 1) {
                line.color = withAlpha(0xFFFFFFFF.toInt(), 0.55f)
                line.strokeWidth = dp(1.2f)
                oval.set(-r * 0.92f, cy - r * 0.3f, r * 0.92f, cy + r * 0.3f)
                canvas.drawArc(oval, 10f, 160f, false, line)
            }
            val shine = 0.55f + 0.45f * sin(time * 1.8f + i * 1.3f)
            fill.color = withAlpha(0xFFFFFFFF.toInt(), 0.75f * shine)
            oval.set(-r * 0.58f, cy - r * 0.64f, -r * 0.18f, cy - r * 0.22f)
            canvas.drawOval(oval, fill)
            if (shine > 0.93f) sparkle(canvas, r * 0.45f, cy - r * 0.45f, dp(3.5f) * (shine - 0.93f) / 0.07f, 0.9f)
        }
    }

    /** Icicle shapes, their shine lines and tips, kept between frames. */
    private val iciclePath = Path()
    private val ledgePath = Path()
    private var icicleKey = 0f
    private var icicleShine = FloatArray(0)
    private var icicleTips = FloatArray(0)

    private fun icicles(canvas: Canvas, width: Float, top: Float, time: Float) {
        val key = width * 13f + top
        if (key != icicleKey) {
            icicleKey = key
            iciclePath.reset()
            ledgePath.reset()
            val shine = ArrayList<Float>()
            val tips = ArrayList<Float>()
            var x = -dp(2f)
            var k = 0
            while (x < width + dp(4f)) {
                val w = dp(4.5f + 3.5f * rand(k, 51))
                val len = dp(6f) + dp(18f) * LENGTHS[k % LENGTHS.size] * (0.6f + 0.4f * rand(k, 53))
                val lean = (rand(k, 55) - 0.5f) * dp(2f)
                val tipX = x + w * 0.5f + lean
                val tipY = top + len
                iciclePath.moveTo(x, top + dp(1f))
                iciclePath.quadTo(x + w * 0.3f, top + len * 0.55f, tipX, tipY)
                iciclePath.quadTo(x + w * 0.72f, top + len * 0.5f, x + w, top + dp(1f))
                iciclePath.close()
                shine += x + w * 0.32f; shine += top + dp(4f); shine += x + w * 0.42f + lean * 0.5f; shine += top + len * 0.62f
                tips += tipX; tips += tipY; tips += top + len * 0.42f
                x += w + dp(1f + 4f * rand(k, 57))
                k++
            }
            // A soft ledge of snow along the top that the icicles grow from.
            ledgePath.moveTo(-dp(2f), top - dp(3f))
            ledgePath.lineTo(width + dp(2f), top - dp(3f))
            var lx = width + dp(2f)
            while (lx > -dp(2f)) {
                ledgePath.lineTo(lx, top + dp(3f) + dp(1.6f) * sin(lx / dp(7f)) + dp(1f) * sin(lx / dp(19f)))
                lx -= dp(3f)
            }
            ledgePath.close()
            icicleShine = shine.toFloatArray()
            icicleTips = tips.toFloatArray()
        }
        fill.color = 0xB8CFE7FF.toInt()
        canvas.drawPath(iciclePath, fill)
        line.color = 0x99FFFFFF.toInt()
        line.strokeWidth = dp(1f)
        canvas.drawLines(icicleShine, line)
        fill.color = 0xF5FFFFFF.toInt()
        canvas.drawPath(ledgePath, fill)
        val count = icicleTips.size / 3
        if (count == 0) return
        // A glint runs along the row of icicles every few seconds.
        for (k in 0 until count) {
            val phase = ((time * 0.35f - k * 0.06f) % 1f + 1f) % 1f
            if (phase < 0.07f) {
                val a = sin(phase / 0.07f * PI.toFloat())
                sparkle(canvas, icicleTips[k * 3], icicleTips[k * 3 + 2], dp(3.5f) * a, a)
            }
        }
        // Now and then a drop of melt water forms on a tip and falls.
        val period = 3.2f
        val cycle = floor(time / period).toInt()
        val k = ((cycle * 7919) % count + count) % count
        val p = time / period - cycle
        val tx = icicleTips[k * 3]
        val ty = icicleTips[k * 3 + 1]
        if (p < 0.55f) {
            val r = dp(1.7f) * (p / 0.55f)
            fill.color = 0xDDE6F4FF.toInt()
            canvas.drawCircle(tx, ty + r, r, fill)
        } else {
            val q = (p - 0.55f) / 0.45f
            fill.color = withAlpha(0xDDE6F4FF.toInt(), 1f - q)
            canvas.drawCircle(tx, ty + dp(2f) + q * q * dp(70f), dp(1.7f), fill)
        }
    }

    private fun snowflakes(canvas: Canvas, width: Float, top: Float, time: Float) {
        hang(canvas, width, top - dp(2f), time, dp(46f), dp(4f), dp(20f), 3f, 0x99FFFFFF.toInt(), 0f, 0f) { i ->
            val r = dp(6f + 3f * rand(i, 7))
            // Paper snowflakes turn slowly on their threads.
            val turn = cos(time * 0.6f + i * 1.1f)
            canvas.save()
            canvas.translate(0f, r + dp(1f))
            canvas.scale(max(0.16f, abs(turn)), 1f)
            canvas.rotate(i * 17f)
            line.color = if (turn < 0f) 0xE6D3E4F5.toInt() else 0xF5FFFFFF.toInt()
            line.strokeWidth = dp(1.5f)
            for (a in 0 until 6) {
                canvas.save()
                canvas.rotate(a * 60f)
                canvas.drawLine(0f, 0f, 0f, -r, line)
                canvas.drawLine(0f, -r * 0.55f, r * 0.3f, -r * 0.82f, line)
                canvas.drawLine(0f, -r * 0.55f, -r * 0.3f, -r * 0.82f, line)
                canvas.restore()
            }
            fill.color = line.color
            canvas.drawCircle(0f, 0f, dp(1.8f), fill)
            canvas.restore()
        }
    }

    private fun stars(canvas: Canvas, width: Float, top: Float, time: Float) {
        hang(canvas, width, top - dp(2f), time, dp(34f), dp(3f), dp(20f), 4f, 0x88FFE9A8.toInt(), 0f, 0f) { i ->
            val r = dp(5f + 3f * rand(i, 9))
            val twinkle = 0.5f + 0.5f * sin(time * 2.2f + i * 1.9f)
            canvas.translate(0f, r * 0.85f)
            glow(canvas, 0f, 0f, r * 2.2f, 0xFFFFD166.toInt(), 0.5f + 0.5f * twinkle)
            star(canvas, r, STARS[i % STARS.size], sin(time * 0.7f + i) * 12f)
            if (twinkle > 0.86f) sparkle(canvas, r * 0.75f, -r * 0.75f, dp(3.5f) * (twinkle - 0.86f) / 0.14f, 1f)
        }
    }

    /** Tinsel strands in three shades, kept between frames. */
    private var tinselKey = 0f
    private val tinselStrands = arrayOf(FloatArray(0), FloatArray(0), FloatArray(0))

    private fun tinsel(canvas: Canvas, width: Float, top: Float, time: Float) {
        val span = max(dp(110f), width / 3f)
        val depth = dp(9f)
        val y0 = top + dp(2f)
        val key = width * 19f + top
        if (key != tinselKey) {
            tinselKey = key
            val lists = arrayOf(ArrayList<Float>(), ArrayList<Float>(), ArrayList<Float>())
            var x = -dp(4f)
            var k = 0
            while (x < width + dp(4f)) {
                val y = y0 + sag(x, span, depth)
                for (n in 0..1) {
                    val a = rand(k * 2 + n, 61) * PI.toFloat()
                    val len = dp(3.5f + 3.5f * rand(k * 2 + n, 63))
                    val out = lists[(k + n) % 3]
                    out += x - cos(a) * len; out += y - sin(a) * len; out += x + cos(a) * len; out += y + sin(a) * len
                }
                x += dp(2f)
                k++
            }
            for (b in 0..2) tinselStrands[b] = lists[b].toFloatArray()
        }
        line.strokeWidth = dp(1.1f)
        for (b in 0..2) {
            line.color = TINSEL[b]
            canvas.drawLines(tinselStrands[b], line)
        }
        // Glints travel along the tinsel.
        val step = dp(64f)
        val count = (width / step).toInt() + 2
        for (k in 0 until count) {
            val x = ((time * dp(26f) + k * step * 1.37f) % (width + dp(20f))) - dp(10f)
            val y = y0 + sag(x, span, depth) + (rand(k, 65) - 0.5f) * dp(6f)
            val a = 0.5f + 0.5f * sin(time * 5f + k * 2.3f)
            sparkle(canvas, x, y, dp(3.5f) * a, a)
        }
        // A small gold star hangs at the low point of every loop.
        var j = 0
        var x = span * 0.5f
        while (x < width + span) {
            if (x > dp(8f) && x < width - dp(8f)) {
                canvas.save()
                canvas.translate(x, y0 + depth)
                canvas.rotate(sin(time * 1.1f + j) * 6f)
                line.color = 0xCCFFE9A8.toInt()
                line.strokeWidth = dp(0.9f)
                canvas.drawLine(0f, 0f, 0f, dp(5f), line)
                canvas.translate(0f, dp(10.5f))
                glow(canvas, 0f, 0f, dp(13f), 0xFFFFD166.toInt(), 0.8f)
                star(canvas, dp(6f), 0xFFFFD166.toInt(), sin(time * 0.8f + j) * 10f)
                canvas.restore()
            }
            x += span
            j++
        }
    }

    // -----------------------------------------------------------------------------------------
    // Party
    // -----------------------------------------------------------------------------------------

    private fun discoBalls(canvas: Canvas, width: Float, top: Float, time: Float) {
        hang(canvas, width, top - dp(2f), time, dp(56f), dp(3f), dp(18f), 3f, 0x99D5D9E0.toInt(), 0f, 0f) { i ->
            val r = dp(7f + 2.5f * rand(i, 15))
            fill.color = 0xFF8A8F98.toInt()
            canvas.drawRect(-dp(1.6f), 0f, dp(1.6f), dp(2.6f), fill)
            val cy = dp(2.6f) + r
            glow(canvas, 0f, cy, r * 2f, 0xFFE0E7FF.toInt(), 0.6f)
            canvas.save()
            path.reset()
            path.addCircle(0f, cy, r, Path.Direction.CW)
            canvas.clipPath(path)
            fill.color = 0xFF4B515C.toInt()
            canvas.drawCircle(0f, cy, r, fill)
            // Rows of mirror tiles scroll sideways so the ball seems to turn.
            val rows = 6
            val rowH = 2f * r / rows
            val spin = time * 0.5f + i * 0.3f
            for (row in 0 until rows) {
                val ry = cy - r + row * rowH
                val mid = ry + rowH * 0.5f - cy
                val rowW = 2f * sqrt(max(0f, r * r - mid * mid))
                if (rowW < dp(2f)) continue
                val cols = max(3, (rowW / (r / 2.6f)).toInt())
                val cw = rowW / cols
                val turned = spin * cols
                val whole = floor(turned).toInt()
                val shift = (turned - whole) * cw
                for (c in -1..cols) {
                    val x = -rowW * 0.5f + c * cw + shift
                    val b = rand((c - whole) * 7 + row * 31 + i * 101, 17)
                    val g = (96 + 150 * b).toInt()
                    fill.color = if (b > 0.93f) TILE_TINTS[((c - whole + row) % TILE_TINTS.size + TILE_TINTS.size) % TILE_TINTS.size]
                    else (0xFF shl 24) or (g shl 16) or (g shl 8) or min(255, g + 10)
                    canvas.drawRect(x + dp(0.4f), ry + dp(0.4f), x + cw - dp(0.4f), ry + rowH - dp(0.4f), fill)
                }
            }
            canvas.restore()
            line.color = 0x66000000
            line.strokeWidth = dp(0.8f)
            canvas.drawCircle(0f, cy, r, line)
            fill.color = 0x40FFFFFF
            canvas.drawCircle(-r * 0.35f, cy - r * 0.38f, r * 0.34f, fill)
            val flash = sin(time * 2.6f + i * 2.1f)
            if (flash > 0.55f) sparkle(canvas, r * 0.42f, cy - r * 0.3f, dp(5f) * (flash - 0.55f) / 0.45f, 1f)
        }
    }

    private fun lanterns(canvas: Canvas, width: Float, top: Float, time: Float, highlight: Int) {
        val span = max(dp(120f), width / 3f)
        val depth = dp(7f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xCC2A2030.toInt(), dp(1.2f))
        val gap = dp(46f)
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            canvas.save()
            canvas.translate(x, y0 + sag(x, span, depth))
            canvas.rotate(sin(time * 1.1f + i * 1.3f) * 5f)
            line.color = 0xCC2A2030.toInt()
            line.strokeWidth = dp(1f)
            canvas.drawLine(0f, 0f, 0f, dp(2f), line)
            val w = dp(6.5f + 1.5f * rand(i, 19))
            val h = dp(8f + 2f * rand(i, 21))
            val cy = dp(3.5f) + h
            val color = if (i % 6 == 5) highlight else LANTERNS[i % LANTERNS.size]
            val flicker = 0.78f + 0.14f * sin(time * 3.1f + i * 2f) + 0.08f * sin(time * 7.3f + i)
            glow(canvas, 0f, cy, w * 2.6f, 0xFFFFB347.toInt(), flicker)
            fill.color = color
            oval.set(-w, cy - h, w, cy + h)
            canvas.drawOval(oval, fill)
            fill.color = withAlpha(0xFFFFE6A8.toInt(), 0.5f * flicker)
            oval.set(-w * 0.55f, cy - h * 0.72f, w * 0.55f, cy + h * 0.72f)
            canvas.drawOval(oval, fill)
            line.color = 0x38000000
            line.strokeWidth = dp(0.8f)
            oval.set(-w * 0.5f, cy - h, w * 0.5f, cy + h)
            canvas.drawOval(oval, line)
            canvas.drawLine(0f, cy - h, 0f, cy + h, line)
            fill.color = 0xFF2A2030.toInt()
            canvas.drawRect(-w * 0.45f, cy - h - dp(1.5f), w * 0.45f, cy - h + dp(1f), fill)
            canvas.drawRect(-w * 0.45f, cy + h - dp(1f), w * 0.45f, cy + h + dp(1.5f), fill)
            line.color = darker(color, 0.75f)
            line.strokeWidth = dp(1.2f)
            canvas.drawLine(0f, cy + h + dp(1.5f), 0f, cy + h + dp(5f), line)
            canvas.restore()
            x += gap
            i++
        }
    }

    private fun hearts(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        val span = max(dp(110f), width / 3f)
        val depth = dp(8f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xCCFFC2D6.toInt(), dp(1.1f))
        hang(canvas, width, y0, time, dp(30f), dp(1f), dp(7f), 6f, 0xCCFFC2D6.toInt(), span, depth) { i ->
            val size = dp(11f + 4f * rand(i, 25))
            // Each heart gives a little beat now and then.
            val beat = sin(time * 3.6f + i * 1.4f).coerceAtLeast(0f).pow(6) * 0.1f
            val color = when (i % 5) {
                0 -> accent
                1 -> highlight
                else -> HEARTS[i % HEARTS.size]
            }
            canvas.save()
            canvas.scale(size * (1f + beat), size * (1f + beat))
            canvas.translate(0f, -0.2f)
            fill.color = color
            canvas.drawPath(heartPath, fill)
            fill.color = 0x59FFFFFF
            oval.set(-0.36f, 0.12f, -0.14f, 0.34f)
            canvas.drawOval(oval, fill)
            canvas.restore()
        }
    }

    // -----------------------------------------------------------------------------------------
    // Seasons
    // -----------------------------------------------------------------------------------------

    /** Points along the blossom branch, kept between frames. */
    private var branchKey = 0f
    private var branchX = FloatArray(0)
    private var branchY = FloatArray(0)

    private fun blossom(canvas: Canvas, width: Float, top: Float, time: Float) {
        val key = width * 23f + top
        val n = 30
        if (key != branchKey) {
            branchKey = key
            branchX = FloatArray(n)
            branchY = FloatArray(n)
            val x0 = -dp(10f); val y0 = top + dp(3f)
            val x1 = width * 0.3f; val y1 = top + dp(26f)
            val x2 = width * 0.62f; val y2 = top - dp(4f)
            val x3 = width * 0.94f; val y3 = top + dp(16f)
            for (k in 0 until n) {
                val t = k / (n - 1f)
                val u = 1f - t
                branchX[k] = u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3
                branchY[k] = u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3
            }
        }
        canvas.save()
        // The whole branch sways a little around the point where it enters the screen.
        canvas.rotate(sin(time * 0.5f) * 0.7f, -dp(10f), top)
        line.color = 0xFF5A3A2E.toInt()
        for (k in 0 until n - 1) {
            line.strokeWidth = dp(5.5f) + (dp(1.4f) - dp(5.5f)) * k / (n - 2f)
            canvas.drawLine(branchX[k], branchY[k], branchX[k + 1], branchY[k + 1], line)
        }
        // Short twigs.
        line.strokeWidth = dp(1.5f)
        for ((t, dir) in TWIGS) {
            val bx = branchX[t]
            val by = branchY[t]
            canvas.drawLine(bx, by, bx + dp(14f), by + dir * dp(12f), line)
        }
        for ((idx, k) in FLOWERS.withIndex()) {
            val bx = branchX[k] + (if (idx % 2 == 0) dp(2f) else -dp(2f))
            val by = branchY[k] + (if (idx % 3 == 0) dp(4f) else -dp(3f))
            flower(canvas, bx, by, dp(4.5f + 1.5f * rand(idx, 27)), sin(time * 0.9f + idx) * 8f + idx * 23f, idx)
        }
        for ((t, dir) in TWIGS) flower(canvas, branchX[t] + dp(14f), branchY[t] + dir * dp(12f), dp(4f), sin(time * 0.7f + t) * 10f + t * 40f, t)
        // Now and then a petal lets go and is gone before it is far from the branch.
        val period = 4.5f
        val cycle = floor(time / period).toInt()
        val p = time / period - cycle
        val k = FLOWERS[((cycle * 5) % FLOWERS.size + FLOWERS.size) % FLOWERS.size]
        canvas.save()
        canvas.translate(branchX[k] + p * dp(16f) + sin(p * 6f) * dp(5f), branchY[k] + p * dp(34f))
        canvas.rotate(p * 360f)
        fill.color = withAlpha(0xFFFFB7D0.toInt(), 1f - p)
        oval.set(-dp(2f), -dp(3.2f), dp(2f), dp(3.2f))
        canvas.drawOval(oval, fill)
        canvas.restore()
        canvas.restore()
    }

    private fun flower(canvas: Canvas, x: Float, y: Float, r: Float, turn: Float, idx: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn)
        fill.color = if (idx % 2 == 0) 0xFFFFB7D0.toInt() else 0xFFFFCCE0.toInt()
        for (p in 0 until 5) {
            canvas.rotate(72f)
            oval.set(-r * 0.46f, -r * 1.05f, r * 0.46f, -r * 0.08f)
            canvas.drawOval(oval, fill)
        }
        fill.color = 0xFFE0487A.toInt()
        canvas.drawCircle(0f, 0f, r * 0.28f, fill)
        canvas.restore()
    }

    private fun leaves(canvas: Canvas, width: Float, top: Float, time: Float) {
        val span = max(dp(110f), width / 3f)
        val depth = dp(8f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xCC8B5E3C.toInt(), dp(1.3f))
        val gap = dp(22f)
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            canvas.save()
            canvas.translate(x, y0 + sag(x, span, depth))
            if (i % 5 == 4) {
                // An acorn between the leaves.
                canvas.rotate(sin(time * 1.2f + i) * 6f)
                line.color = 0xFF6B4423.toInt()
                line.strokeWidth = dp(1f)
                canvas.drawLine(0f, 0f, 0f, dp(3f), line)
                fill.color = 0xFFC08A4D.toInt()
                oval.set(-dp(3.6f), dp(5f), dp(3.6f), dp(13f))
                canvas.drawOval(oval, fill)
                fill.color = 0xFF6B4423.toInt()
                oval.set(-dp(4.2f), dp(2.6f), dp(4.2f), dp(7.4f))
                canvas.drawOval(oval, fill)
            } else {
                val lean = if (i % 2 == 0) 24f else -24f
                canvas.rotate(lean + sin(time * 1.3f + i * 1.1f) * 7f)
                val len = dp(11f + 3f * rand(i, 29))
                val color = LEAVES[i % LEAVES.size]
                canvas.save()
                canvas.scale(len, len)
                fill.color = color
                canvas.drawPath(leafPath, fill)
                canvas.restore()
                line.color = darker(color, 0.6f)
                line.strokeWidth = dp(0.9f)
                canvas.drawLine(0f, 0f, 0f, len * 0.85f, line)
            }
            canvas.restore()
            x += gap
            i++
        }
    }

    // -----------------------------------------------------------------------------------------
    // Halloween
    // -----------------------------------------------------------------------------------------

    /** The twig the bats hang from, kept between frames. */
    private val twigPath = Path()
    private var twigKey = 0f

    private fun bats(canvas: Canvas, width: Float, top: Float, time: Float) {
        val key = width * 29f + top
        if (key != twigKey) {
            twigKey = key
            twigPath.reset()
            var tx = -dp(4f)
            twigPath.moveTo(tx, top + dp(2f) + sin(tx / dp(31f)) * dp(1.6f))
            while (tx < width + dp(8f)) {
                tx += dp(6f)
                twigPath.lineTo(tx, top + dp(2f) + sin(tx / dp(31f)) * dp(1.6f))
            }
        }
        line.color = 0xFF6B5444.toInt()
        line.strokeWidth = dp(2.4f)
        canvas.drawPath(twigPath, line)
        val gap = dp(62f)
        var i = 0
        var x = gap * 0.45f
        while (x < width) {
            val bx = x + (rand(i, 33) - 0.5f) * dp(16f)
            val by = top + dp(2f) + sin(bx / dp(31f)) * dp(1.6f)
            // Every few seconds a bat stretches its wings for a moment.
            val cycle = 7f + 4f * rand(i, 35)
            val t = (time + rand(i, 37) * cycle) % cycle
            val open = when {
                t < 0.3f -> t / 0.3f
                t < 1.1f -> 1f
                t < 1.5f -> 1f - (t - 1.1f) / 0.4f
                else -> 0f
            }
            val k = open * (0.8f + 0.2f * sin(time * 16f))
            canvas.save()
            canvas.translate(bx, by)
            canvas.rotate(sin(time * 0.9f + i) * 4f)
            // Bats are drawn a little larger, in a dusky purple with a faint glow, so they stand
            // out on dark screens.
            canvas.scale(1.35f, 1.35f)
            glow(canvas, 0f, dp(11f), dp(16f), 0xFFB18CFF.toInt(), 0.55f)
            line.color = BAT
            line.strokeWidth = dp(1f)
            canvas.drawLine(-dp(1.2f), 0f, -dp(1f), dp(4f), line)
            canvas.drawLine(dp(1.2f), 0f, dp(1f), dp(4f), line)
            fill.color = BAT
            for (side in 0..1) {
                val s = if (side == 0) -1f else 1f
                path.reset()
                path.moveTo(0f, dp(4f))
                path.lineTo(s * dp(3.5f + 13f * k), dp(2.5f + 3f * k))
                path.quadTo(s * dp(2.8f + 11f * k), dp(6f + 2f * k), s * dp(2.9f + 10f * k), dp(9f + 1.5f * k))
                path.quadTo(s * dp(2.4f + 6f * k), dp(10f + k), s * dp(2.6f + 5.5f * k), dp(12.5f))
                path.quadTo(s * dp(1.8f + 2.5f * k), dp(13f), s * dp(1.6f), dp(15f))
                path.lineTo(0f, dp(15f))
                path.close()
                canvas.drawPath(path, fill)
            }
            oval.set(-dp(3.4f), dp(4f), dp(3.4f), dp(15f))
            canvas.drawOval(oval, fill)
            canvas.drawCircle(0f, dp(15.5f), dp(3.4f), fill)
            // Ears point down because the bat hangs upside down.
            path.reset()
            path.moveTo(-dp(2.8f), dp(17f)); path.lineTo(-dp(1.2f), dp(18f)); path.lineTo(-dp(2.4f), dp(21f)); path.close()
            path.moveTo(dp(2.8f), dp(17f)); path.lineTo(dp(1.2f), dp(18f)); path.lineTo(dp(2.4f), dp(21f)); path.close()
            canvas.drawPath(path, fill)
            if ((time + i * 0.7f) % 4f >= 0.14f) {
                fill.color = 0xFFFFC94D.toInt()
                canvas.drawCircle(-dp(1.3f), dp(15f), dp(0.8f), fill)
                canvas.drawCircle(dp(1.3f), dp(15f), dp(0.8f), fill)
            }
            canvas.restore()
            x += gap
            i++
        }
    }

    private fun pumpkins(canvas: Canvas, width: Float, top: Float, time: Float) {
        val span = max(dp(110f), width / 3f)
        val depth = dp(7f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xE61F2A1C.toInt(), dp(1.3f))
        val gap = dp(38f)
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            canvas.save()
            canvas.translate(x, y0 + sag(x, span, depth))
            canvas.rotate(sin(time + i * 1.4f) * 4f)
            val r = dp(6f + rand(i, 39))
            val cy = dp(4.5f) + r
            val flicker = 0.7f + 0.2f * sin(time * 4.1f + i * 1.7f) + 0.1f * sin(time * 9.7f + i)
            glow(canvas, 0f, cy, r * 2.6f, 0xFFFF9F1C.toInt(), flicker)
            fill.color = 0xFF3F7D2C.toInt()
            canvas.drawRect(-dp(1.2f), 0f, dp(1.2f), dp(5f), fill)
            fill.color = 0xFFD9661A.toInt()
            oval.set(-r * 1.05f, cy - r * 0.86f, r * 0.15f, cy + r * 0.86f)
            canvas.drawOval(oval, fill)
            oval.set(-r * 0.15f, cy - r * 0.86f, r * 1.05f, cy + r * 0.86f)
            canvas.drawOval(oval, fill)
            fill.color = 0xFFF28C28.toInt()
            oval.set(-r * 0.55f, cy - r * 0.9f, r * 0.55f, cy + r * 0.9f)
            canvas.drawOval(oval, fill)
            // A carved face glows from inside.
            fill.color = withAlpha(0xFFFFE07A.toInt(), 0.6f + 0.4f * flicker)
            path.reset()
            path.moveTo(-r * 0.55f, cy - r * 0.1f); path.lineTo(-r * 0.32f, cy - r * 0.45f); path.lineTo(-r * 0.1f, cy - r * 0.1f); path.close()
            path.moveTo(r * 0.55f, cy - r * 0.1f); path.lineTo(r * 0.32f, cy - r * 0.45f); path.lineTo(r * 0.1f, cy - r * 0.1f); path.close()
            path.moveTo(-r * 0.6f, cy + r * 0.15f)
            path.lineTo(-r * 0.3f, cy + r * 0.3f); path.lineTo(-r * 0.15f, cy + r * 0.15f); path.lineTo(0f, cy + r * 0.32f)
            path.lineTo(r * 0.15f, cy + r * 0.15f); path.lineTo(r * 0.3f, cy + r * 0.3f); path.lineTo(r * 0.6f, cy + r * 0.15f)
            path.quadTo(0f, cy + r * 0.85f, -r * 0.6f, cy + r * 0.15f)
            path.close()
            canvas.drawPath(path, fill)
            canvas.restore()
            x += gap
            i++
        }
    }

    // -----------------------------------------------------------------------------------------
    // Night sky, weather and sea
    // -----------------------------------------------------------------------------------------

    /** A crescent moon with a radius of 1, built once. */
    private val moonPath: Path by lazy {
        val outer = Path().apply { addCircle(0f, 0f, 1f, Path.Direction.CW) }
        val bite = Path().apply { addCircle(0.42f, -0.22f, 0.86f, Path.Direction.CW) }
        Path().apply { op(outer, bite, Path.Op.DIFFERENCE) }
    }

    private fun moon(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int) {
        hang(canvas, width, top - dp(2f), time, dp(40f), dp(3f), dp(20f), 3.5f, 0x80FFE9A8.toInt(), 0f, 0f) { i ->
            when (i % 5) {
                1 -> {
                    val r = dp(9.5f)
                    canvas.translate(0f, r * 0.9f)
                    glow(canvas, 0f, 0f, r * 2.2f, 0xFFFFE9A8.toInt(), 0.9f)
                    canvas.save()
                    canvas.rotate(-20f)
                    canvas.scale(r, r)
                    fill.color = 0xFFFFE9A8.toInt()
                    canvas.drawPath(moonPath, fill)
                    canvas.restore()
                }
                3 -> {
                    val r = dp(5.5f)
                    canvas.translate(0f, r + dp(1f))
                    fill.color = blend(accent, 0xFFB59CFF.toInt(), 0.5f)
                    canvas.drawCircle(0f, 0f, r, fill)
                    fill.color = 0x33000000
                    canvas.drawCircle(r * 0.3f, r * 0.25f, r * 0.75f, fill)
                    canvas.save()
                    canvas.rotate(-18f)
                    line.color = 0xFFFFD6A5.toInt()
                    line.strokeWidth = dp(1.3f)
                    oval.set(-r * 1.8f, -r * 0.42f, r * 1.8f, r * 0.42f)
                    canvas.drawArc(oval, 0f, 180f, false, line)
                    canvas.restore()
                }
                else -> {
                    val r = dp(4.5f + 2.5f * rand(i, 45))
                    val twinkle = 0.5f + 0.5f * sin(time * 2.4f + i * 1.7f)
                    canvas.translate(0f, r * 0.85f)
                    glow(canvas, 0f, 0f, r * 2.2f, 0xFFFFE9A8.toInt(), twinkle)
                    star(canvas, r, 0xFFFFF1C1.toInt(), sin(time * 0.6f + i) * 14f)
                }
            }
        }
    }

    private fun clouds(canvas: Canvas, width: Float, top: Float, time: Float) {
        hang(canvas, width, top - dp(2f), time, dp(68f), dp(2f), dp(10f), 2.5f, 0x80FFFFFF.toInt(), 0f, 0f) { i ->
            val s = 0.8f + 0.2f * rand(i, 47)
            canvas.translate(0f, sin(time * 0.8f + i) * dp(1.5f))
            canvas.scale(s, s)
            // Raindrops hang under the cloud on their own threads.
            for (d in 0..2) {
                val len = dp(4f + 3f * ((d + i) % 3))
                canvas.save()
                canvas.translate((d - 1) * dp(7f), dp(14f))
                canvas.rotate(sin(time * 1.4f + d * 1.9f + i) * 7f)
                line.color = 0x80FFFFFF.toInt()
                line.strokeWidth = dp(0.8f)
                canvas.drawLine(0f, 0f, 0f, len, line)
                fill.color = 0xFF7FB8FF.toInt()
                path.reset()
                path.moveTo(0f, len)
                path.lineTo(-dp(2.1f), len + dp(4f))
                path.lineTo(dp(2.1f), len + dp(4f))
                path.close()
                canvas.drawPath(path, fill)
                canvas.drawCircle(0f, len + dp(4.6f), dp(2.3f), fill)
                canvas.restore()
            }
            fill.color = 0xFFC9D6E6.toInt()
            cloud(canvas, dp(1.5f))
            fill.color = 0xFFF4F7FB.toInt()
            cloud(canvas, 0f)
        }
    }

    private fun cloud(canvas: Canvas, dy: Float) {
        canvas.drawCircle(-dp(8f), dp(9f) + dy, dp(6f), fill)
        canvas.drawCircle(dp(1f), dp(6f) + dy, dp(8f), fill)
        canvas.drawCircle(dp(9.5f), dp(9.5f) + dy, dp(5.5f), fill)
        oval.set(-dp(13f), dp(8f) + dy, dp(14.5f), dp(15f) + dy)
        canvas.drawRoundRect(oval, dp(3.5f), dp(3.5f), fill)
    }

    private fun jellyfish(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        val gap = dp(78f)
        var i = 0
        var x = gap * 0.5f
        while (x < width) {
            val color = when (i % 4) {
                0 -> 0xFFFF8FD8.toInt()
                1 -> 0xFF8FD8FF.toInt()
                2 -> blend(accent, 0xFFB79CFF.toInt(), 0.5f)
                else -> blend(highlight, 0xFFFF8FD8.toInt(), 0.5f)
            }
            // Each jellyfish bobs slowly and its bell squeezes as it swims.
            val bob = sin(time * 0.7f + i * 2f) * dp(4f)
            val pulse = sin(time * 1.6f + i)
            val w = dp(11f) * (1f + 0.08f * pulse)
            val h = dp(9f) * (1f - 0.08f * pulse)
            canvas.save()
            canvas.translate(x + (rand(i, 49) - 0.5f) * dp(20f), top + dp(13f + 8f * rand(i, 31)) + bob)
            canvas.rotate(sin(time * 0.5f + i) * 6f)
            glow(canvas, 0f, -h * 0.4f, w * 2.2f, color, 0.8f)
            line.color = withAlpha(color, 0.6f)
            line.strokeWidth = dp(1.1f)
            for (k in 0..4) {
                val x0 = (k - 2) * w * 0.32f
                path.reset()
                path.moveTo(x0, 0f)
                for (seg in 1..5) {
                    path.lineTo(x0 + sin(time * 2.2f + seg * 0.9f + k * 1.3f + i) * dp(1.9f) * seg / 5f, seg * dp(3.6f))
                }
                canvas.drawPath(path, line)
            }
            fill.color = withAlpha(color, 0.8f)
            path.reset()
            path.moveTo(-w, 0f)
            path.cubicTo(-w, -h * 1.35f, w, -h * 1.35f, w, 0f)
            path.quadTo(w * 0.66f, dp(2.2f), w * 0.33f, 0f)
            path.quadTo(0f, dp(2.2f), -w * 0.33f, 0f)
            path.quadTo(-w * 0.66f, dp(2.2f), -w, 0f)
            path.close()
            canvas.drawPath(path, fill)
            fill.color = 0x59FFFFFF
            oval.set(-w * 0.62f, -h * 0.9f, -w * 0.12f, -h * 0.45f)
            canvas.drawOval(oval, fill)
            canvas.restore()
            x += gap
            i++
        }
    }

    private fun jars(canvas: Canvas, width: Float, top: Float, time: Float) {
        val span = max(dp(130f), width / 3f)
        val depth = dp(7f)
        val y0 = top + dp(1f)
        wire(canvas, width, y0, span, depth, 0xCC9C8160.toInt(), dp(1.2f))
        hang(canvas, width, y0, time, dp(54f), dp(2f), dp(10f), 4f, 0xCC9C8160.toInt(), span, depth) { i ->
            val w = dp(7.5f)
            val h = dp(14f)
            line.color = 0xCCB8B8B8.toInt()
            line.strokeWidth = dp(1f)
            oval.set(-w * 0.62f, 0f, w * 0.62f, dp(10f))
            canvas.drawArc(oval, 180f, 180f, false, line)
            val body = dp(8.5f)
            val mid = body + h * 0.5f
            // Fireflies drift and blink inside the jar, and the jar glows with them.
            var light = 0f
            for (k in 0..2) light += sin(time * 2.5f + k * 2.1f + i * 1.7f).coerceAtLeast(0f)
            glow(canvas, 0f, mid, w * 2.6f, 0xFFE8FF6A.toInt(), 0.35f + 0.3f * light)
            fill.color = 0x26FFFFFF
            oval.set(-w * 0.78f, body, w * 0.78f, body + h)
            canvas.drawRoundRect(oval, dp(4f), dp(4f), fill)
            for (k in 0..2) {
                val fx = sin(time * (0.9f + 0.3f * k) + k * 2f + i) * w * 0.42f
                val fy = mid + cos(time * (0.7f + 0.2f * k) + k * 1.3f + i) * h * 0.3f
                val b = 0.25f + 0.75f * sin(time * 2.5f + k * 2.1f + i * 1.7f).coerceAtLeast(0f)
                fill.color = withAlpha(0xFFE8FF6A.toInt(), 0.4f * b)
                canvas.drawCircle(fx, fy, dp(3.2f), fill)
                fill.color = withAlpha(0xFFFBFFC8.toInt(), b)
                canvas.drawCircle(fx, fy, dp(1.2f), fill)
            }
            line.color = 0x99E8F4FF.toInt()
            line.strokeWidth = dp(1f)
            canvas.drawRoundRect(oval, dp(4f), dp(4f), line)
            line.color = 0x66FFFFFF
            canvas.drawLine(-w * 0.5f, body + dp(3f), -w * 0.5f, body + h - dp(4f), line)
            fill.color = 0xFFC9A646.toInt()
            canvas.drawRect(-w * 0.66f, dp(5f), w * 0.66f, body + dp(0.5f), fill)
        }
    }

    private fun notes(canvas: Canvas, width: Float, top: Float, time: Float, accent: Int, highlight: Int) {
        hang(canvas, width, top - dp(2f), time, dp(38f), dp(3f), dp(18f), 5f, 0x80FFFFFF.toInt(), 0f, 0f) { i ->
            val color = when (i % 3) { 0 -> accent; 1 -> highlight; else -> 0xFFF5F5F7.toInt() }
            val bounce = 1f + 0.08f * sin(time * 5f + i).coerceAtLeast(0f).pow(3)
            canvas.scale(bounce, bounce)
            fill.color = color
            line.color = color
            line.strokeWidth = dp(1.5f)
            if (i % 3 == 1) {
                // Two notes joined by a beam; the thread holds the middle of the beam.
                path.reset()
                path.moveTo(-dp(5f), dp(0.5f)); path.lineTo(dp(6f), -dp(1f)); path.lineTo(dp(6f), dp(1.8f)); path.lineTo(-dp(5f), dp(3.3f)); path.close()
                canvas.drawPath(path, fill)
                canvas.drawLine(-dp(4.4f), dp(2f), -dp(4.4f), dp(13f), line)
                canvas.drawLine(dp(5.4f), dp(0.5f), dp(5.4f), dp(11.5f), line)
                noteHead(canvas, -dp(7f), dp(13.5f))
                noteHead(canvas, dp(2.8f), dp(12f))
            } else {
                canvas.drawLine(dp(2.6f), 0f, dp(2.6f), dp(12f), line)
                if (i % 3 == 0) {
                    path.reset()
                    path.moveTo(dp(2.6f), 0f)
                    path.quadTo(dp(8.5f), dp(3.5f), dp(6.5f), dp(9f))
                    canvas.drawPath(path, line)
                }
                noteHead(canvas, 0f, dp(12.5f))
            }
        }
    }

    private fun noteHead(canvas: Canvas, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(-22f)
        oval.set(-dp(3.4f), -dp(2.4f), dp(3.4f), dp(2.4f))
        canvas.drawOval(oval, fill)
        canvas.restore()
    }

    // -----------------------------------------------------------------------------------------
    // Snow on the mini player
    // -----------------------------------------------------------------------------------------

    // All geometry belongs to a completed cap. Height only constrains the effective radius.
    private data class CapKey(val width: Float, val radius: Float, val seed: Int)
    private class Cap(
        val path: Path,
        val sparkles: FloatArray,
        val pieces: Array<Path> = emptyArray(),
        val cuts: FloatArray = FloatArray(0),
    )

    private val capCache = object : LinkedHashMap<CapKey, Cap>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CapKey, Cap>?): Boolean = size > CAP_CACHE_SIZE
    }

    /**
     * Draws snow resting on the top of a card [width] by [height] whose corners have [radius].
     * The snow follows the card's outline: it lies thickest along the top, wraps round the
     * rounded corners and thins out on their way down, so it fits a pill-shaped player as well
     * as a square one. [seed] varies the drifts per card.
     */
    fun snowcap(canvas: Canvas, width: Float, height: Float, radius: Float, seed: Int) {
        if (!width.isFinite() || !height.isFinite() || !radius.isFinite() ||
            !density.isFinite() || density <= 0f || width <= dp(16f) || height <= 0f) return
        val r = radius.coerceIn(0f, min(width, height) / 2f)
        val key = CapKey(width, r, Math.floorMod(seed, 97))
        val cap = capCache.getOrPut(key) { buildCap(width, r, key.seed) }
        val capSparkles = cap.sparkles
        fill.color = 0x40A9C8E8
        canvas.save()
        canvas.translate(0f, dp(1.4f))
        drawCap(canvas, cap)
        canvas.restore()
        fill.color = 0xF7FFFFFF.toInt()
        drawCap(canvas, cap)
        fill.color = 0xFFFFFFFF.toInt()
        var k = 0
        while (k + 1 < capSparkles.size) {
            canvas.drawCircle(capSparkles[k], capSparkles[k + 1], dp(0.9f), fill)
            k += 2
        }
    }

    private fun buildCap(width: Float, r: Float, seed: Int): Cap {
        // The snow wraps this far round each corner, measured from the top.
        val wrap = (65.0 * PI / 180.0).toFloat()
        val arc = r * wrap
        val flat = width - 2f * r
        val total = 2f * arc + flat
        val n = max(12, (total / dp(2.5f)).toInt())
        val ox = FloatArray(n + 1)
        val oy = FloatArray(n + 1)
        val ix = FloatArray(n + 1)
        val iy = FloatArray(n + 1)
        val ramp = max(arc * 0.9f, dp(12f))
        val phase = (seed % 97) * 0.37f
        val sparkles = ArrayList<Float>()
        val start = (1.5 * PI).toFloat() - wrap
        for (k in 0..n) {
            val s = total * k / n
            val px: Float
            val py: Float
            val nx: Float
            val ny: Float
            if (r > 0f && s < arc) {
                val a = start + s / r
                nx = cos(a); ny = sin(a)
                px = r + r * nx; py = r + r * ny
            } else if (r <= 0f || s <= arc + flat) {
                nx = 0f; ny = -1f
                px = r + (s - arc); py = 0f
            } else {
                val a = (1.5 * PI).toFloat() + (s - arc - flat) / r
                nx = cos(a); ny = sin(a)
                px = width - r + r * nx; py = r + r * ny
            }
            val taper = smooth(min(s, total - s) / ramp)
            val bumps = 0.74f + 0.16f * sin(s / dp(9f) + phase) + 0.1f * sin(s / dp(23f) + phase * 2f)
            val t = dp(6.5f) * taper * bumps
            // Snow hangs over the edge a little, with a few rounded drips along the top.
            var inset = dp(1.6f) * taper
            if (s > arc && s < arc + flat) {
                val d = ((s + seed * dp(5f)) % dp(37f)) / dp(37f)
                if (d < 0.2f) inset += dp(3.2f) * sin(d / 0.2f * PI.toFloat()) * taper * (0.6f + 0.4f * rand((s / dp(37f)).toInt(), seed))
            }
            ox[k] = px + nx * t; oy[k] = py + ny * t
            ix[k] = px - nx * inset; iy[k] = py - ny * inset
            if (k % 9 == seed % 9 && taper > 0.6f) {
                sparkles += px + nx * t * 0.45f; sparkles += py + ny * t * 0.45f
            }
        }
        val capPath = Path()
        capPath.moveTo(ox[0], oy[0])
        for (k in 1..n) capPath.lineTo(ox[k], oy[k])
        for (k in n downTo 0) capPath.lineTo(ix[k], iy[k])
        capPath.close()
        return splitCap(capPath, sparkles.toFloatArray(), ox, oy, ix, iy)
    }

    /**
     * Fills the snow with [fill]. When the cap is cut into pieces, each piece is drawn inside a
     * rectangle clip that ends where the next one begins. Rectangle clips are not anti-aliased,
     * so neighbouring clips share every pixel between them exactly once. Each piece reaches a
     * few pixels past its clip, so within the clip it has the same edges as the whole cap, and
     * the result matches a single fill of the outline.
     */
    private fun drawCap(canvas: Canvas, cap: Cap) {
        val pieces = cap.pieces
        val capCuts = cap.cuts
        if (pieces.isEmpty()) {
            canvas.drawPath(cap.path, fill)
            return
        }
        for (i in pieces.indices) {
            canvas.save()
            canvas.clipRect(capCuts[i], -CAP_OPEN, capCuts[i + 1], CAP_OPEN)
            canvas.drawPath(pieces[i], fill)
            canvas.restore()
        }
    }

    /**
     * Cuts the snow into pieces when its bounds are larger than [CAP_PIECE_AREA]. The outer
     * edge runs through ([ox], [oy]) and the inner edge through ([ix], [iy]), as in the outline.
     * Each piece repeats the points of the outline that lie in or near its clip and is closed
     * outside the clip, so inside the clip it has exactly the edges of the whole cap.
     */
    private fun splitCap(capPath: Path, sparkles: FloatArray, ox: FloatArray, oy: FloatArray, ix: FloatArray, iy: FloatArray): Cap {
        val bounds = RectF()
        capPath.computeBounds(bounds, true)
        val area = bounds.width() * bounds.height()
        val count = max(kotlin.math.ceil(area / CAP_PIECE_AREA).toInt(), kotlin.math.ceil(bounds.width() / CAP_PIECE_WIDTH).toInt())
        val last = ox.size - 1
        if (count <= 1 || last < 2) return Cap(capPath, sparkles)
        // Edges that change a pixel's coverage lie within about a pixel of it.
        val margin = dp(3f)
        val cuts = FloatArray(count + 1) { i -> bounds.left + bounds.width() * i / count }
        cuts[0] = -CAP_OPEN
        cuts[count] = CAP_OPEN
        val pieces = Array(count) { Path() }
        for (i in 0 until count) {
            // First and last points of this piece: every point outside them, and the closing
            // edge at each end, lie more than [margin] outside the clip.
            var a = 0
            if (i > 0) {
                while (a < last && max(ox[a + 1], ix[a + 1]) < cuts[i] - margin) a++
            }
            var b = last
            if (i < count - 1) {
                while (b > 0 && min(ox[b - 1], ix[b - 1]) > cuts[i + 1] + margin) b--
            }
            if (b <= a) return Cap(capPath, sparkles)
            val piece = pieces[i]
            piece.moveTo(ox[a], oy[a])
            for (k in a + 1..b) piece.lineTo(ox[k], oy[k])
            for (k in b downTo a) piece.lineTo(ix[k], iy[k])
            piece.close()
        }
        return Cap(capPath, sparkles, pieces, cuts)
    }

    companion object {
        /**
         * Largest area, in pixels, of one piece of the snow cap. The graphics library fills a
         * path through its coverage atlas only when the path's bounds are small; the limit in
         * current Skia builds is an area of 256 by 256 pixels, and this value stays below it.
         */
        private const val CAP_PIECE_AREA = 40000f

        /** Widest piece of the snow cap, in pixels, which keeps each piece well inside the atlas. */
        private const val CAP_PIECE_WIDTH = 800f

        private const val CAP_CACHE_SIZE = 4

        /** A clip bound far outside any card, used where a piece's clip is open. */
        private const val CAP_OPEN = 1e6f

        private val BULBS = intArrayOf(
            0xFFFF4545.toInt(), 0xFFFFD23F.toInt(), 0xFF3BD16F.toInt(), 0xFF3FA9FF.toInt(), 0xFFFF5FD2.toInt(), 0xFFFF9F1C.toInt(),
        )
        private val BAUBLES = intArrayOf(
            0xFFE53945.toInt(), 0xFFF2C14E.toInt(), 0xFF2FB36B.toInt(), 0xFF3E8EF7.toInt(), 0xFFD9DEE8.toInt(), 0xFFB05CF0.toInt(),
        )
        private const val BAT = 0xFF4B3A63.toInt()
        private val STARS = intArrayOf(0xFFFFD166.toInt(), 0xFFFFE9A8.toInt(), 0xFFFFC145.toInt())
        private val TINSEL = intArrayOf(0xFFFFD166.toInt(), 0xFFE0A526.toInt(), 0xFFFFF1C1.toInt())
        private val TILE_TINTS = intArrayOf(0xFFFF9BE0.toInt(), 0xFF9BE7FF.toInt(), 0xFFFFF09B.toInt())
        private val LANTERNS = intArrayOf(0xFFE8433A.toInt(), 0xFFFF8A3D.toInt(), 0xFFF2C14E.toInt(), 0xFFFF5FA2.toInt(), 0xFFE8433A.toInt())
        private val HEARTS = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF8FB1.toInt(), 0xFFFFC2D6.toInt(), 0xFFE5383B.toInt())
        private val LEAVES = intArrayOf(0xFFE4572E.toInt(), 0xFFF29E4C.toInt(), 0xFFF1C453.toInt(), 0xFFB5442C.toInt(), 0xFF9C6B30.toInt())

        /** Thread lengths cycle through these fractions so neighbouring items hang at different heights. */
        private val LENGTHS = floatArrayOf(0.15f, 0.8f, 0.45f, 1f, 0.3f, 0.65f)

        /** Points along the blossom branch where twigs grow, with the direction they bend. */
        private val TWIGS = listOf(6 to 1f, 13 to -1f, 19 to 1f, 24 to -1f)

        /** Points along the blossom branch that carry flowers. */
        private val FLOWERS = intArrayOf(2, 4, 7, 9, 11, 14, 16, 18, 21, 23, 26, 28)

        internal fun withAlpha(color: Int, a: Float): Int =
            (((color ushr 24) * a.coerceIn(0f, 1f)).toInt() shl 24) or (color and 0xFFFFFF)

        /** [color] with its red, green and blue scaled by [f]. */
        internal fun darker(color: Int, f: Float): Int {
            val r = ((color shr 16 and 0xFF) * f).toInt()
            val g = ((color shr 8 and 0xFF) * f).toInt()
            val b = ((color and 0xFF) * f).toInt()
            return (color and -0x1000000) or (r shl 16) or (g shl 8) or b
        }

        /** The colour [t] of the way from [a] to [b], fully opaque. */
        internal fun blend(a: Int, b: Int, t: Float): Int {
            fun ch(shift: Int) = ((a shr shift and 0xFF) + ((b shr shift and 0xFF) - (a shr shift and 0xFF)) * t).toInt()
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** A repeatable value between 0 and 1 for item [i]; [salt] gives each use its own sequence. */
        internal fun rand(i: Int, salt: Int): Float {
            val v = sin(i * 12.9898f + salt * 78.233f) * 43758.547f
            return v - floor(v)
        }

        /** Smoothstep from 0 to 1 over [x] between 0 and 1. */
        private fun smooth(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}
