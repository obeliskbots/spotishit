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
package com.music.spotui.ui.drive

import android.graphics.Bitmap
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.music.spotui.R
import com.music.spotui.ui.components.rememberAnimationsActive
import com.music.spotui.ui.components.svgPathNodes
import com.music.spotui.ui.onboarding.BrandCrimson
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The mark of Google Drive in its six parts, on a field of 87.3 x 78. */
internal object DriveMark {
    const val WIDTH = 87.3f
    const val HEIGHT = 78f

    class Part(outline: String, val color: Color, val middle: Offset) {
        val path: Path = svgPathNodes(outline).toPath()
    }

    val parts: List<Part> by lazy {
        listOf(
            Part("M6.6 66.85l3.85 6.65c.8 1.4 1.95 2.5 3.3 3.3l13.75-23.8h-27.5c0 1.55.4 3.1 1.2 4.5z", Color(0xFF0066DA), Offset(14f, 65f)),
            Part("M43.65 25l-13.75-23.8c-1.35.8-2.5 1.9-3.3 3.3l-25.4 44a9.06 9.06 0 0 0-1.2 4.5h27.5z", Color(0xFF00AC47), Offset(21f, 29f)),
            Part("M73.55 76.8c1.35-.8 2.5-1.9 3.3-3.3l1.6-2.75 7.65-13.25c.8-1.4 1.2-2.95 1.2-4.5h-27.502l5.852 11.5z", Color(0xFFEA4335), Offset(74f, 64f)),
            Part("M43.65 25l13.75-23.8c-1.35-.8-2.9-1.2-4.5-1.2h-18.5c-1.6 0-3.15.45-4.5 1.2z", Color(0xFF00832D), Offset(43.6f, 10f)),
            Part("M59.8 53h-32.3l-13.75 23.8c1.35.8 2.9 1.2 4.5 1.2h50.8c1.6 0 3.15-.45 4.5-1.2z", Color(0xFF2684FC), Offset(43.6f, 66f)),
            Part("M73.4 26.5l-12.7-22c-.8-1.4-1.95-2.5-3.3-3.3l-13.75 23.8 16.15 28h27.45c0-1.55-.4-3.1-1.2-4.5z", Color(0xFFFFBA00), Offset(65f, 27f)),
        )
    }

    val whole: Path by lazy { Path().apply { parts.forEach { addPath(it.path) } } }
}

/** Draws the finished mark into the whole field. */
internal fun DrawScope.driveMark() {
    withTransform({ scale(size.width / DriveMark.WIDTH, size.height / DriveMark.HEIGHT, Offset.Zero) }) {
        DriveMark.parts.forEach { drawPath(it.path, it.color) }
    }
}

/**
 * The picture of the Google Drive page: things of the app fly from the mirror ball into Drive (see
 * [DriveFlight]). It fills the page; [stage] says where the ball and the mark stand. It draws in
 * every frame, because it is seen for a few moments only. With [still] it shows one full moment
 * and does not move. Once [connected], the mark lights up in the colours of Drive.
 */
@Composable
internal fun DriveScene(stage: DriveStage, still: Boolean, connected: Boolean, modifier: Modifier = Modifier) {
    val clock = rememberSceneClock(still)
    val party = remember(connected) { if (connected) clock.longValue / 1000f else -1f }
    val context = LocalContext.current
    val ball = ImageBitmap.imageResource(R.mipmap.ic_launcher_foreground)
    val tilePx = with(LocalDensity.current) { TILE.roundToPx() }
    var tiles by remember { mutableStateOf<List<ImageBitmap>>(emptyList()) }
    LaunchedEffect(tilePx) {
        tiles = withContext(Dispatchers.IO) {
            val covers = DriveTile.covers(context, tilePx).iterator()
            DriveTile.ALL.mapIndexed { i, tile -> tile.draw(tilePx, if (i % 2 == 0 && covers.hasNext()) covers.next() else null) }
        }
    }
    val painter = remember(stage, tiles, ball) { ScenePainter(stage, tiles, ball) }
    Canvas(modifier) { with(painter) { draw(clock.longValue / 1000f, party) } }
}

private val TILE = 62.dp

/** The time since the picture was opened, in milliseconds. It rests while nobody sees the page. */
@Composable
private fun rememberSceneClock(still: Boolean): LongState {
    val elapsed = remember { mutableLongStateOf(if (still) STILL_MS else 0L) }
    val moving = rememberAnimationsActive(respectReducedMotion = false) && !still
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                // After a pause the picture goes on where it stood.
                elapsed.longValue += ((now - last) / 1_000_000L).coerceAtMost(LONGEST_STEP_MS)
                last = now
            }
        }
    }
    return elapsed
}

private const val STILL_MS = 6_400L
private const val LONGEST_STEP_MS = 50L

private class ScenePainter(private val stage: DriveStage, private val tiles: List<ImageBitmap>, private val ball: ImageBitmap) {
    private val flight = DriveFlight(stage, DriveTile.ALL.size)
    private val u = stage.unit
    private val drive = Offset(stage.x, stage.driveY)
    private val centre = Offset(stage.x, stage.ballY)

    /** Draws the moment [t]; [party] is when Drive was connected, or -1. */
    fun DrawScope.draw(t: Float, party: Float) {
        val open = settle(part(t, 0f, 1.1f))
        val built = part(t, 1.25f, 2.15f)
        val beat = DriveFlight.beat(t)
        val joined = if (party >= 0f) t - party else -1f
        val flash = when {
            joined >= 0f -> exp(-joined * 2.4f)
            t > DriveFlight.BUILT -> exp(-(t - DriveFlight.BUILT) * 3.2f)
            else -> 0f
        }
        val float = sin(t * 1.05f) * u * 3.5f

        drawRect(BrandNight)
        lights(t, open, built)
        specks(t, open)
        strands(t, beat)

        // A thing goes round behind and in front of the ball, and at the end into the middle of the mark.
        val places = tiles.indices.map { flight.place(it, t) }
        fun things(layer: (DriveFlight.Place) -> Boolean) = places.forEachIndexed { i, place -> if (place != null && layer(place)) thing(i, place, t) }
        things { it.trail < ARRIVING && it.spot.z < 0f }
        mirrorBall(t, open)
        things { it.trail < ARRIVING && it.spot.z >= 0f }

        if (t > 1.2f) glow(WHITE, drive, u * (92f + 70f * flash + 46f * beat), 0.13f * built + 0.8f * flash + 0.22f * beat)
        mark(t, beat, flash, float)
        things { it.trail >= ARRIVING }
        rings(t, float)
        if (joined >= 0f) STRANDS.forEachIndexed { i, color -> ring(drive + Offset(0f, float), joined - i * 0.16f, color, large = true) }
    }

    /** Red light around the ball and Drive's colours drifting behind its mark. */
    private fun DrawScope.lights(t: Float, open: Float, built: Float) {
        glow(BrandRed, centre, u * mix(60f, 330f, open), 0.42f * open)
        glow(BrandCrimson, Offset(stage.x + sin(t * 0.4f) * u * 60f, size.height * 0.95f), u * 340f, 0.5f * open)
        glow(BLUE_LIGHT, drive + Offset(-u * (95f + 20f * sin(t * 0.5f)), u * 30f), u * 230f, 0.34f * built)
        glow(GREEN_LIGHT, drive + Offset(-u * (20f - 40f * sin(t * 0.37f)), -u * 90f), u * 220f, 0.3f * built)
        glow(YELLOW_LIGHT, drive + Offset(u * (110f + 20f * cos(t * 0.43f)), u * 5f), u * 200f, 0.24f * built)
    }

    /** Squares of light thrown by the mirror ball; near Drive they take on its colours. */
    private fun DrawScope.specks(t: Float, open: Float) {
        for (i in 0 until SPECKS) {
            val ring = 0.35f + (i * 0.7548f) % 1f * 1.25f
            val angle = (i * 0.6180339f) % 1f * TURN + t * (0.16f + 0.07f * (i % 3)) * (if (i % 2 == 1) 1f else -1f)
            val at = Offset(
                stage.x + cos(angle) * ring * size.width * 0.62f,
                stage.ballY - u * 40f + sin(angle) * ring * size.height * 0.47f,
            )
            val twinkle = 0.5f + 0.5f * sin(t * 2.1f + i * 1.7f)
            val high = 1f - (at.y - stage.driveY) / (stage.ballY - stage.driveY)
            val color = if (high > 0.55f) STRANDS[i % 3] else if (i % 4 != 0) PINK else BrandRedHot
            val side = u * (4.4f + i % 5 * 2.2f)
            withTransform({
                translate(at.x, at.y)
                rotate(angle * 0.6f * DEGREES, Offset.Zero)
                scale(1f, 0.62f, Offset.Zero)
            }) {
                drawRoundRect(
                    color, Offset(-side / 2f, -side / 2f), Size(side, side), CornerRadius(side * 0.18f),
                    alpha = open * (0.05f + 0.2f * twinkle), blendMode = BlendMode.Plus,
                )
            }
        }
    }

    /** Three strands of light that wind from the ball up to Drive. */
    private fun DrawScope.strands(t: Float, beat: Float) {
        val reach = smooth(part(t, 0.55f, 1.65f))
        if (reach <= 0f) return
        val heads = 1f - part(t, 1.5f, 1.9f)
        for (k in STRANDS.indices) {
            val color = STRANDS[k]
            var before = flight.strand(k, 0f, t)
            for (n in 1..PIECES) {
                val s = n / PIECES.toFloat() * reach
                val here = flight.strand(k, s, t)
                val front = (here.z + 1f) / 2f
                val head = exp(-(reach - s) * 9f) * heads
                val wave = 0.5f + 0.5f * sin(s * 15f - t * 6.5f + k * 2f)
                val force = ((0.1f + 0.42f * front) * (0.45f + 0.55f * wave) + head * 0.7f + beat * 0.16f * s).coerceIn(0f, 1f)
                val from = Offset(before.x, before.y)
                val to = Offset(here.x, here.y)
                glow(color, to, u * (13f + 9f * front + 12f * head), force * 0.5f)
                drawLine(color, from, to, u * (0.8f + 2f * front + 2.4f * head), StrokeCap.Butt, alpha = force, blendMode = BlendMode.Plus)
                before = here
            }
            if (heads > 0f) glow(color, Offset(before.x, before.y), u * 34f, 0.9f * heads)
            beads(k, reach, t)
        }
    }

    /** Beads of light that run up strand [k]. */
    private fun DrawScope.beads(k: Int, reach: Float, t: Float) {
        for (b in 0 until 4) {
            val s = (t * 0.42f + b / 4f + k * 0.11f) % 1f
            if (s > reach) continue
            val at = flight.strand(k, s, t)
            val front = (at.z + 1f) / 2f
            glow(WHITE, Offset(at.x, at.y), u * (3f + 6f * front), 0.85f * sin(PI.toFloat() * s) * (0.45f + 0.55f * front))
        }
    }

    private fun DrawScope.mirrorBall(t: Float, open: Float) {
        val born = if (t < 0.9f) spring(part(t, 0.05f, 0.9f)) else 1f
        if (born <= 0f) return
        val kick = if (t > DriveFlight.READY) 1f + 0.05f * exp(-abs((t - DriveFlight.READY).mod(DriveFlight.EVERY) - 0.05f) * 9f) else 1f
        glow(BrandRedHot, centre, u * (118f + 12f * sin(t * 1.7f)) * born, 0.75f)
        val side = u * 236f * born * kick
        withTransform({
            translate(centre.x, centre.y + sin(t * 0.9f) * u * 3f)
            rotate((sin(t * 0.85f) * 0.06f - (1f - open) * 1.2f) * DEGREES, Offset.Zero)
        }) {
            picture(ball, side, 1f)
        }
        // A star of light on its upper edge.
        val twinkle = (0.5f + 0.5f * sin(t * 2.3f)).pow(3)
        val star = centre + Offset(-u * 24f, -u * 30f)
        glow(WHITE, star, u * 22f * twinkle * born, 0.9f * twinkle)
        val arm = u * 16f * twinkle
        drawLine(WHITE, star - Offset(arm, 0f), star + Offset(arm, 0f), u * 1.2f, alpha = 0.7f * twinkle, blendMode = BlendMode.Plus)
        drawLine(WHITE, star - Offset(0f, arm), star + Offset(0f, arm), u * 1.2f, alpha = 0.7f * twinkle, blendMode = BlendMode.Plus)
    }

    /** Thing [i], with a trail of light behind it on its way to Drive. */
    private fun DrawScope.thing(i: Int, place: DriveFlight.Place, t: Float) {
        val wide = u * 58f
        if (place.trail > 0f) {
            val start = flight.started(i, t)
            for (n in 1 until TRAIL) {
                val q = place.trail - n * 0.008f
                if (q <= 0f) break
                val at = flight.wind(i, start, q)
                val near = mix(0.55f, 1f, (at.z + 1f) / 2f)
                val rest = 1f - n / (TRAIL + 2f)
                val alpha = 0.3f * rest * rest * near * (place.trail * 6f).coerceAtMost(1f)
                glow(DriveTile.ALL[i].light, Offset(at.x, at.y), wide * mix(0.3f, 0.44f, rest) * near * (1f - at.rise * 0.45f), alpha)
            }
        }
        withTransform({
            translate(place.spot.x, place.spot.y)
            rotate(place.spin * DEGREES, Offset.Zero)
        }) {
            picture(tiles[i], wide * (1f + 2f * DriveTile.ROOM) * place.scale.coerceAtLeast(0.01f), place.alpha.coerceIn(0f, 1f))
        }
    }

    /** Drive's mark: its parts arrive along the strands and close with a flash. */
    private fun DrawScope.mark(t: Float, beat: Float, flash: Float, float: Float) {
        if (t <= 1.25f) return
        val swell = 1f + 0.1f * beat + 0.16f * flash * sin(((t - DriveFlight.BUILT) * 4f).coerceIn(0f, 1f) * PI.toFloat())
        val scale = u * 1.42f * swell
        withTransform({
            translate(drive.x, drive.y + float)
            scale(scale, scale, Offset.Zero)
            translate(-DriveMark.WIDTH / 2f, -DriveMark.HEIGHT / 2f)
        }) {
            if (t > DriveFlight.BUILT + 0.1f) {
                DriveMark.parts.forEach { drawPath(it.path, it.color) }
                shine(t)
            } else {
                DriveMark.parts.forEachIndexed { i, part -> arriving(i, part, t, scale) }
            }
        }
    }

    private fun DrawScope.arriving(i: Int, part: DriveMark.Part, t: Float, scale: Float) {
        val x = part(t, 1.25f + i * 0.05f, 1.85f + i * 0.05f)
        if (x <= 0f) return
        val there = spring(x)
        val left = 1f - there
        val from = flight.strand(i % 3, 0.82f, t)
        val size = mix(0.4f, 1f, there.coerceIn(0f, 1f))
        withTransform({
            translate(
                (from.x - drive.x) / scale * left * 1.5f + (part.middle.x - DriveMark.WIDTH / 2f) * left * 1.7f,
                (from.y - drive.y) / scale * left + (part.middle.y - DriveMark.HEIGHT / 2f) * left * 1.2f,
            )
            rotate(left * (if (i % 2 == 1) 2.4f else -2.4f) * DEGREES, part.middle)
            scale(size, size, part.middle)
        }) {
            drawPath(part.path, part.color, alpha = (x * 2.5f).coerceAtMost(1f))
        }
    }

    /** A band of light that crosses the finished mark now and then. */
    private fun DrawScope.shine(t: Float) {
        val way = (t - 2.4f).mod(5.4f) / 1.1f
        if (t < 2.4f || way >= 1f) return
        val x = mix(-40f, 130f, smooth(way))
        clipPath(DriveMark.whole) {
            withTransform({ translate(x - 18f, 0f) }) {
                drawRect(BAND, Offset(0f, -10f), Size(36f, 100f))
            }
        }
    }

    /** Rings that leave the mark when it closes and whenever something arrives. */
    private fun DrawScope.rings(t: Float, float: Float) {
        val at = drive + Offset(0f, float)
        ring(at, t - DriveFlight.BUILT, WHITE, large = true)
        ring(at, t - DriveFlight.BUILT - 0.12f, STRANDS[2], large = true)
        val ago = DriveFlight.landed(t)
        if (ago < 0f) return
        val arrival = DriveFlight.arrival(t, DriveTile.ALL.size)
        val color = DriveTile.ALL[arrival].light
        ring(at, ago, color, large = false)
        val x = (ago / 0.85f).coerceAtMost(1f)
        if (x >= 1f) return
        for (n in 0 until 12) {
            val angle = n / 12f * TURN + arrival
            val spark = drive + Offset(
                cos(angle) * u * mix(36f, 100f + n % 3 * 18f, settle(x)),
                sin(angle) * u * mix(32f, 86f + n % 4 * 12f, settle(x)),
            )
            glow(if (n % 2 == 1) WHITE else color, spark, u * 5f * (1f - x), 1f - x)
        }
    }

    private fun DrawScope.ring(at: Offset, ago: Float, color: Color, large: Boolean) {
        val x = ago / if (large) 1f else 0.8f
        if (x < 0f || x >= 1f) return
        drawCircle(
            color,
            radius = u * mix(40f, if (large) 230f else 120f, settle(x)),
            center = at,
            alpha = (1f - x) * if (large) 0.9f else 0.6f,
            style = Stroke(u * mix(if (large) 7f else 4f, 0.4f, x)),
            blendMode = BlendMode.Plus,
        )
    }

    private fun DrawScope.picture(image: ImageBitmap, side: Float, alpha: Float) {
        val px = side.roundToInt().coerceAtLeast(1)
        drawImage(image, dstOffset = IntOffset(-px / 2, -px / 2), dstSize = IntSize(px, px), alpha = alpha)
    }

    /** Light of [color] around [at], added to what lies below it. */
    private fun DrawScope.glow(color: Color, at: Offset, radius: Float, alpha: Float) {
        val side = (radius * 2f).roundToInt()
        if (side <= 0 || alpha <= 0f) return
        drawImage(
            image = LIGHT,
            dstOffset = IntOffset((at.x - radius).roundToInt(), (at.y - radius).roundToInt()),
            dstSize = IntSize(side, side),
            alpha = alpha.coerceAtMost(1f),
            colorFilter = tints.getOrPut(color) { ColorFilter.tint(color) },
            blendMode = BlendMode.Plus,
        )
    }

    private val tints = HashMap<Color, ColorFilter>()

    private companion object {
        val WHITE = Color.White
        val PINK = Color(0xFFFFD9DE)
        val BLUE_LIGHT = Color(0xFF1F6FFF)
        val GREEN_LIGHT = Color(0xFF00B050)
        val YELLOW_LIGHT = Color(0xFFFFB000)
        val STRANDS = listOf(Color(0xFF00C853), Color(0xFFFFC21A), Color(0xFF3D8BFF))
        val BAND = Brush.horizontalGradient(
            0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.75f), 1f to Color.Transparent, startX = 0f, endX = 36f,
        )
        const val SPECKS = 54
        const val PIECES = 46
        const val TRAIL = 44

        /** From this part of its way on, a thing is drawn in front of the mark. */
        const val ARRIVING = 0.64f
        const val DEGREES = 180f / PI.toFloat()

        /** A round light that fades to its edge; it is tinted where it is drawn. */
        val LIGHT: ImageBitmap by lazy {
            val picture = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            val paint = android.graphics.Paint()
            paint.shader = RadialGradient(
                64f, 64f, 64f, intArrayOf(-1, 0x66FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP,
            )
            android.graphics.Canvas(picture).drawRect(0f, 0f, 128f, 128f, paint)
            picture.asImageBitmap()
        }
    }
}
