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

package com.music.spotui.preview

import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import com.music.spotui.lyrics.SpicyArt
import com.music.spotui.lyrics.SpicyBackdrop
import com.music.spotui.lyrics.SpicyCanvasShader
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.play.BarsSource
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.awaitVisible
import com.music.spotui.ui.components.rememberAnimationsActive
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.delay

/**
 * The movement of one card without a Canvas video: the levels of the clip that is heard, its beat
 * and the drift of the backdrop. [frame] changes with every step and is read only while drawing,
 * so a step redraws the moving parts and recomposes nothing.
 */
internal class ReelPulse {
    val levels = FloatArray(BarsSource.BANDS)
    var beat = 0f
        private set

    /** The backdrop's own time. Each card starts elsewhere, so no two look the same. */
    var time = Random.nextFloat() * 200f
        private set
    var frame by mutableIntStateOf(0)
        private set

    /** Changes with every second step, and with every step while a beat is felt; the backdrop follows it. */
    var backdropFrame by mutableIntStateOf(0)
        private set

    private var speed = REST_SPEED
    private val heard = FloatArray(BarsSource.BANDS)

    /** Moves on by [dt] seconds; [read] gives the levels heard in the frame of [now], or -1 when there are none. */
    fun step(now: Long, dt: Float, drifting: Boolean, read: (Long, FloatArray) -> Float) {
        val measured = read(now, heard)
        val live = measured >= 0f
        for (i in levels.indices) {
            val target = if (live) heard[i].coerceIn(0f, 1f) else 0f
            levels[i] += (target - levels[i]) * (1f - exp(-dt * if (target > levels[i]) RISE else FALL))
        }
        val hit = if (live) measured.coerceIn(0f, 1f) else 0f
        beat += (hit - beat) * (1f - exp(-dt * if (hit > beat) RISE else FALL))
        speed += (drift(live) - speed) * (1f - exp(-dt * 5f))
        if (drifting) time += dt * speed
        frame++
        if (drifting && (beat > 0.12f || frame % 2 == 0)) backdropFrame++
    }

    /** The backdrop drifts faster with louder sound and jumps ahead on a beat, as on Now Playing. */
    private fun drift(live: Boolean): Float {
        if (!live) return REST_SPEED
        val loudness = 20f * log10(max(0.01f, levels.sum() / levels.size))
        return (0.5f + max(0f, (loudness + 40f) / 40f) * 0.8f + if (beat > 0.12f) beat * 2.2f else 0f).coerceIn(0.65f, 3.4f)
    }

    /** True once everything has come to rest after the sound stopped. */
    val settled: Boolean get() = beat < 0.01f && levels.all { it < 0.01f }

    companion object {
        private const val REST_SPEED = 0.1f
        private const val RISE = 38f
        private const val FALL = 13f
    }
}

/**
 * The [ReelPulse] of a card. It runs only while the card is [active], visible and [playing], and
 * for the moment it takes to come to rest after a pause.
 */
@Composable
internal fun rememberReelPulse(active: Boolean, playing: Boolean, read: (Long, FloatArray) -> Float): ReelPulse {
    val pulse = remember { ReelPulse() }
    val context = LocalContext.current
    val moving = rememberAnimationsActive()
    LaunchedEffect(active, playing, moving) {
        if (!moving || (!active && pulse.settled)) return@LaunchedEffect
        val drifting = SpicyBackdrop.motion(context)
        var last = 0L
        while ((active && playing) || !pulse.settled) {
            if (!SpicyPerformance.analyze()) {
                awaitVisible()
                last = 0L
                continue
            }
            awaitFrameStep { now ->
                val dt = if (last == 0L) 0.016f else min(0.1f, (now - last) / 1e9f)
                last = now
                pulse.step(now, dt, drifting && active, read)
            }
        }
    }
    return pulse
}

/**
 * Draws the living backdrop of the cards with one shader for the whole feed. Every card records
 * its own small picture from it, which is then stretched over the card, so the cards that rest
 * cost nothing while the one on screen moves.
 */
@RequiresApi(33)
internal class ReelLiving {
    private val shader = RuntimeShader(SpicyCanvasShader.source())
    private val paint = Paint()
    private var held: SpicyArt.Entry? = null

    fun DrawScope.paint(entry: SpicyArt.Entry, time: Float) {
        if (held !== entry) {
            val picture = entry.blurred
            val input = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            shader.setInputBuffer("u_previous", input)
            shader.setInputBuffer("u_current", input)
            shader.setFloatUniform("u_previousSize", picture.width.toFloat(), picture.height.toFloat())
            shader.setFloatUniform("u_currentSize", picture.width.toFloat(), picture.height.toFloat())
            held = entry
        }
        shader.setFloatUniform("u_resolution", size.width, size.height)
        shader.setFloatUniform("u_time", time)
        shader.setFloatUniform("u_blend", 1f)
        paint.shader = shader
        drawIntoCanvas { it.nativeCanvas.drawPaint(paint) }
    }
}

/** The feed's [ReelLiving], or null where the system has no such shaders; the cards then show a still picture. */
@Composable
internal fun rememberReelLiving(): ReelLiving? = remember {
    if (Build.VERSION.SDK_INT < 33) null
    else runCatching { ReelLiving() }.onFailure { Log.w("SpotishitReel", "living backdrop unavailable", it) }.getOrNull()
}

/** The colours of the still picture, those of the living one: more saturated and two thirds as bright. */
private val stillPaint by lazy {
    Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val matrix = ColorMatrix().apply { setSaturation(1.5f) }
        matrix.postConcat(ColorMatrix().apply { setScale(0.65f, 0.65f, 0.65f, 1f) })
        colorFilter = ColorMatrixColorFilter(matrix)
    }
}

/** How bright a picture is on average, from 0 to 1. */
private fun brightness(picture: android.graphics.Bitmap): Float = runCatching {
    val small = android.graphics.Bitmap.createScaledBitmap(picture, 8, 8, true)
    try {
        val pixels = IntArray(64)
        small.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        pixels.sumOf { (it shr 16 and 255) * 0.2126 + (it shr 8 and 255) * 0.7152 + (it and 255) * 0.0722 }.toFloat() / (64f * 255f)
    } finally {
        if (small !== picture) small.recycle()
    }
}.getOrDefault(0f)

/**
 * How much black goes over the backdrop of a picture as bright as [brightness], so that white text
 * stays readable on a white cover too. Dark and middle colours are left as they are.
 */
internal fun reelShade(brightness: Float): Float {
    val drawn = brightness * 0.65f
    return if (drawn <= BRIGHTEST) 0f else 1f - BRIGHTEST / drawn
}

/** The smallest size the catalogue has of a cover; it is blurred, so more would not be seen. */
private fun smallCover(cover: String): String = cover
    .replace("spotify:image:", "https://i.scdn.co/image/")
    .replace("ab67616d0000b273", "ab67616d00004851")
    .replace("ab67616d00001e02", "ab67616d00004851")

private const val COVER_RETRY_MS = 4_000L

/**
 * The backdrop of a card: the colours of its [cover] in slow movement, driven by the clip through
 * [pulse]. Until the cover is loaded the card has the [base] colour. [opacity] is read while
 * drawing.
 */
@Composable
internal fun ReelBackdrop(cover: String, base: Color, pulse: ReelPulse, living: ReelLiving?, opacity: () -> Float) {
    val address = remember(cover) { smallCover(cover) }
    val context = LocalContext.current
    var entry by remember(address) { mutableStateOf(SpicyArt.cached(address)) }
    val shown = remember(address) { Animatable(if (entry != null) 1f else 0f) }
    LaunchedEffect(address) {
        // A cover that could not be loaded is asked for again while the card is shown.
        while (entry == null && address.isNotEmpty()) {
            SpicyArt.request(context, address) { ready -> if (ready != null) entry = ready }
            delay(COVER_RETRY_MS)
        }
    }
    LaunchedEffect(entry) { if (entry != null) shown.animateTo(1f, tween(260)) }
    val layer = rememberGraphicsLayer()
    val shade = remember(entry) { entry?.let { reelShade(brightness(it.blurred)) } ?: 0f }
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = opacity() }) {
        val picture = entry
        if (picture == null || shown.value < 1f) drawRect(base)
        if (picture == null) return@Canvas
        val alpha = shown.value
        if (living != null && Build.VERSION.SDK_INT >= 33) {
            pulse.backdropFrame
            val small = WIDEST / max(size.width, size.height)
            val area = IntSize((size.width * small).roundToInt().coerceAtLeast(1), (size.height * small).roundToInt().coerceAtLeast(1))
            layer.compositingStrategy = CompositingStrategy.Offscreen
            layer.record(size = area) { with(living) { paint(picture, pulse.time) } }
            layer.alpha = alpha
            scale(size.width / area.width, size.height / area.height, pivot = Offset.Zero) { drawLayer(layer) }
        } else {
            val side = max(size.width, size.height)
            stillPaint.alpha = (alpha * 255).roundToInt()
            drawIntoCanvas {
                it.nativeCanvas.drawBitmap(
                    picture.blurred,
                    null,
                    android.graphics.RectF((size.width - side) / 2f, (size.height - side) / 2f, (size.width + side) / 2f, (size.height + side) / 2f),
                    stillPaint,
                )
            }
        }
        if (shade > 0f) drawRect(Color.Black, alpha = shade * alpha)
    }
}

/** The longer side of the small picture the backdrop is drawn in, in pixels. */
private const val WIDEST = 320f

/** The brightest a backdrop is on average, from 0 to 1. */
private const val BRIGHTEST = 0.44f
