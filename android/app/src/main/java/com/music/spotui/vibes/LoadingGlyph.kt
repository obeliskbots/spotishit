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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.components.awaitVisible
import com.music.spotui.ui.components.rememberAnimationsActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Time constant of the ring's fill: about half the ring after 1 s, three quarters after 2 s. */
private const val FILL_TAU_MS = 1_400f

/** The fill never passes this share of the ring until playback actually starts. */
internal const val LOADING_FILL_LIMIT = 0.9f

/** One full turn of the ring while it fills. */
private const val TURN_MS = 1_700f

/** One rise and fall of the pause bars in the middle. */
private const val WAVE_MS = 820f

/** One stretch and shrink of the ring while it waits for a connection. */
private const val BREATH_MS = 1_300f

/**
 * How far the loading ring has filled after [elapsedMs]: quickly at first, then more slowly,
 * approaching [LOADING_FILL_LIMIT]. The ring keeps turning, so a long wait still shows motion.
 */
internal fun loadingFill(elapsedMs: Long): Float =
    LOADING_FILL_LIMIT * (1f - exp(-elapsedMs.coerceAtLeast(0L) / FILL_TAU_MS))

/**
 * Heights of the two pause bars, as shares of their full height, at [elapsedMs]. The bars rise
 * and fall a quarter turn apart, so the middle of the button keeps moving while a song starts.
 */
internal fun loadingBarLevels(elapsedMs: Long): Pair<Float, Float> {
    fun level(offset: Float): Float {
        val phase = (elapsedMs / WAVE_MS + offset) * 2f * PI.toFloat()
        return 0.58f + 0.42f * (0.5f + 0.5f * sin(phase))
    }
    return level(0f) to level(0.25f)
}

/**
 * The play button's loading state. A ring fills around two pause bars: fast at first and then
 * more slowly, with a bright head and a fading tail, while the bars rise and fall. The pause bars
 * show that the tap was taken and that tapping again stops the start. When [done] turns true
 * (the audio has started) the ring closes and the bars settle at full height; the caller's exit
 * animation then widens and fades it.
 *
 * With [waiting] (the player is waiting for a connection, with no end in sight) the ring does
 * not fill; it stretches and shrinks as it turns.
 */
@Composable
fun LoadingGlyph(
    tint: Color,
    size: Dp,
    stroke: Dp,
    modifier: Modifier = Modifier,
    waiting: Boolean = false,
    done: Boolean = false,
) {
    val elapsed = remember { mutableLongStateOf(0L) }
    val finish = remember { Animatable(0f) }
    val active = rememberAnimationsActive(respectReducedMotion = false)
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        val start = withFrameMillis { it } - elapsed.longValue
        while (true) {
            if (!SpicyPerformance.analyze()) {
                awaitVisible()
                continue
            }
            if (finish.value >= 1f) break
            withFrameMillis { elapsed.longValue = it - start }
        }
    }
    LaunchedEffect(done) {
        if (done) finish.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
    }
    Box(modifier.size(size)) {
        Canvas(Modifier.size(size).graphicsLayer()) {
            drawLoading(elapsed.longValue, tint, stroke.toPx(), waiting, finish.value)
        }
    }
}

/** Draws one frame of [LoadingGlyph]. */
private fun DrawScope.drawLoading(elapsedMs: Long, tint: Color, strokePx: Float, waiting: Boolean, finish: Float) {
    val minSide = minOf(size.width, size.height)
    val radius = (minSide - strokePx) / 2f
    if (radius <= 0f) return
    val turn = 360f * (elapsedMs / TURN_MS)
    val sweep = if (waiting) {
        val breath = 0.5f - 0.5f * cos(elapsedMs / BREATH_MS * 2f * PI.toFloat())
        50f + 170f * breath
    } else {
        (loadingFill(elapsedMs) * 360f).coerceAtLeast(18f)
    }.let { it + (360f - it) * finish }

    // The track: the whole ring, faint.
    drawCircle(tint.copy(alpha = 0.14f * tint.alpha), radius = radius, style = Stroke(strokePx))

    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2f, radius * 2f)
    val share = (sweep / 360f).coerceIn(0.01f, 1f)
    rotate(degrees = -90f + turn, pivot = center) {
        // The filled part runs from a faint tail to a bright head. The sweep gradient starts at
        // the arc's start, which the rotation above moved to the tail.
        val tail = tint.copy(alpha = tint.alpha * (0.22f + 0.78f * finish))
        val stops = if (share >= 0.999f) arrayOf(0f to tail, 1f to tint) else arrayOf(0f to tail, share to tint, 1f to tint)
        drawArc(
            brush = Brush.sweepGradient(colorStops = stops, center = center),
            startAngle = 0f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(strokePx),
        )
        // The head: a round end with a soft glow that pulses with the bars.
        val headAngle = sweep * (PI.toFloat() / 180f)
        val head = Offset(center.x + radius * cos(headAngle), center.y + radius * sin(headAngle))
        val pulse = 0.5f + 0.5f * sin(elapsedMs / WAVE_MS * 2f * PI.toFloat())
        drawCircle(tint.copy(alpha = tint.alpha * (0.1f + 0.1f * pulse) * (1f - finish)), radius = strokePx * 1.3f, center = head)
        drawCircle(tint, radius = strokePx / 2f, center = head)
    }

    // The pause bars in the middle.
    val (left, right) = loadingBarLevels(elapsedMs)
    val barWidth = maxOf(minSide * 0.12f, 1.5.dp.toPx())
    val gap = minSide * 0.1f
    val fullHeight = minSide * 0.34f
    val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
    val leftHeight = fullHeight * (left + (1f - left) * finish)
    drawRoundRect(
        color = tint,
        topLeft = Offset(center.x - gap / 2f - barWidth, center.y - leftHeight / 2f),
        size = Size(barWidth, leftHeight),
        cornerRadius = corner,
    )
    val rightHeight = fullHeight * (right + (1f - right) * finish)
    drawRoundRect(
        color = tint,
        topLeft = Offset(center.x + gap / 2f, center.y - rightHeight / 2f),
        size = Size(barWidth, rightHeight),
        cornerRadius = corner,
    )
}

/**
 * The small dot in front of a playback status line ("Loading playback", "Waiting for internet").
 * While [pulsing] a ring widens from it and fades, once a second.
 */
@Composable
fun PulsingStatusDot(color: Color, pulsing: Boolean, modifier: Modifier = Modifier, size: Dp = 6.dp) {
    val active = pulsing && rememberAnimationsActive()
    if (!active) {
        Box(modifier.size(size).drawBehind { drawCircle(color) })
        return
    }
    val transition = rememberInfiniteTransition(label = "Status dot")
    val wave = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_000, easing = LinearEasing), RepeatMode.Restart),
        label = "Status dot ring",
    )
    Box(
        modifier.size(size).graphicsLayer().drawBehind {
            val w = wave.value
            val r = this.size.minDimension / 2f
            drawCircle(color.copy(alpha = color.alpha * 0.45f * (1f - w)), radius = r * (1f + 1.4f * w))
            drawCircle(color, radius = r * (0.85f + 0.15f * sin(w * PI.toFloat())))
        },
    )
}
