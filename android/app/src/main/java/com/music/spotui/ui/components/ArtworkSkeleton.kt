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
package com.music.spotui.ui.components

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The placeholder drawn where a cover is still loading: a dark card with a diagonal light sweep,
 * a softly pulsing ring and three moving bars (the look of [ArtworkLoadingPlaceholder]'s compact
 * form). It replaces the static disc picture on lists and shelves.
 *
 * Memory and work are kept small on purpose: there is one [Painter] for the whole app, it holds
 * no bitmap, and every visible placeholder reads one shared clock ([SkeletonClock]). The clock
 * runs on the frame callback only while at least one placeholder was drawn in the last frames,
 * so a screen whose covers have loaded does no work at all. With reduced motion or a battery
 * saving mode, and after a long wait, the placeholder stays still.
 */
object ArtworkSkeleton {

    /** The animated placeholder for a cover that is loading. */
    val loading: Painter = SkeletonPainter(animated = true)

    /** The still placeholder for a cover that could not be loaded. */
    val failed: Painter = SkeletonPainter(animated = false)
}

/**
 * [ArtworkSkeleton.loading], with the motion setting of [LocalContext] applied. Use it as the
 * `loading` placeholder of an image.
 */
@Composable
fun artworkSkeleton(): Painter {
    SkeletonClock.refresh(LocalContext.current)
    return ArtworkSkeleton.loading
}

/** The shared clock behind every visible placeholder. */
internal object SkeletonClock : Choreographer.FrameCallback {
    /** Milliseconds of animation time; placeholders read it while drawing. */
    val time = mutableLongStateOf(0L)

    /** True when the placeholders should not move (reduced motion, saving mode, a long wait). */
    @Volatile
    var still = false
        private set

    private var motionOff = false
    private var checkedAt = 0L
    private var running = false
    private var runStart = 0L
    private var lastDraw = 0L
    private var tired = false

    /** Re-reads the motion setting at most every few seconds. */
    fun refresh(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (checkedAt != 0L && now - checkedAt < 4_000L) return
        checkedAt = now
        motionOff = runCatching { com.music.spotui.vibes.Vibes.reducedMotion(context) }.getOrDefault(false)
        still = motionOff || tired
    }

    /** Called from a placeholder's draw: starts the clock when it is not running. */
    fun drawn() {
        val now = SystemClock.uptimeMillis()
        // After a pause in drawing (the covers loaded, the screen changed), a later wait may move again.
        if (now - lastDraw > IDLE_RESET_MS && tired) {
            tired = false
            still = motionOff
        }
        lastDraw = now
        if (running || still || !com.music.spotui.lyrics.SpicyPerformance.analyze()) return
        running = true
        runStart = now
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val now = SystemClock.uptimeMillis()
        if (now - lastDraw > STOP_AFTER_MS || still || !com.music.spotui.lyrics.SpicyPerformance.analyze()) {
            running = false
            return
        }
        if (now - runStart > MAX_RUN_MS) {
            // A cover that never arrives (no connection) should not keep the screen redrawing.
            tired = true
            still = true
            running = false
            time.longValue = time.longValue + 1
            return
        }
        time.longValue = frameTimeNanos / 1_000_000L
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** No placeholder drawn for this long stops the clock. */
    private const val STOP_AFTER_MS = 120L

    /** The longest the clock runs without a pause in drawing. */
    private const val MAX_RUN_MS = 20_000L

    /** A pause in drawing this long lets the placeholders move again. */
    private const val IDLE_RESET_MS = 1_500L
}

private val SKELETON_CARD = Color(0xFF17181F)
private val SKELETON_CARD_EDGE = Color(0xFF1E2029)

/** The sweep's colours across a unit square, diagonal; transparent at both ends. */
private val SKELETON_SWEEP = Brush.linearGradient(
    colors = listOf(
        Color.Transparent,
        Color.White.copy(alpha = 0.07f),
        Color.White.copy(alpha = 0.13f),
        Color.White.copy(alpha = 0.07f),
        Color.Transparent,
    ),
    start = Offset.Zero,
    end = Offset(1f, 1f),
)

/** Draws the placeholder; one instance per kind for the whole app. */
private class SkeletonPainter(private val animated: Boolean) : Painter() {
    override val intrinsicSize: Size get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return
        // Reading the clock ties this draw, and only the draw, to its frames; while the clock is
        // stopped nothing writes it, so a still placeholder costs nothing after it is drawn.
        if (animated) SkeletonClock.drawn()
        val clock = if (animated) SkeletonClock.time.longValue else 0L
        val moving = animated && !SkeletonClock.still
        val t = if (moving) clock else 0L
        drawRect(SKELETON_CARD)
        // A slightly lighter lower half gives the card some depth without a gradient shader.
        drawRect(SKELETON_CARD_EDGE, topLeft = Offset(0f, h * 0.55f), size = Size(w, h * 0.45f), alpha = 0.5f)

        val minDim = min(w, h)
        val center = Offset(w / 2f, h / 2f)

        if (moving) {
            // The sweep: one shared gradient over a unit square, scaled to the band and moved
            // across the card, so no shader is built per frame.
            val sweep = -0.6f + 2.2f * ((t % 1_500L) / 1_500f)
            val band = minDim * 0.55f
            val startX = (w + band) * sweep - band
            val startY = (h + band) * sweep - band
            withTransform({
                translate(startX, startY)
                scale(band, band, Offset.Zero)
            }) {
                drawRect(
                    brush = SKELETON_SWEEP,
                    topLeft = Offset(-startX / band, -startY / band),
                    size = Size(w / band, h / band),
                )
            }
        }

        // Pulse 0..1..0 over 3.2 s, eased at both ends.
        val pulse = if (moving) {
            val x = (t % 3_200L) / 1_600f
            val r = if (x < 1f) x else 2f - x
            r * r * (3f - 2f * r)
        } else {
            0.5f
        }
        val phase = if (moving) (2.0 * PI * ((t % 1_200L) / 1_200.0)).toFloat() else 0f
        val dim = if (animated) 1f else 0.6f

        drawCircle(
            color = Color.White.copy(alpha = (0.12f + 0.08f * pulse) * dim),
            radius = minDim * (0.24f + 0.03f * pulse),
            center = center,
            style = Stroke(width = (minDim * 0.04f).coerceAtLeast(1.5f)),
        )
        val barW = (minDim * 0.07f).coerceAtLeast(2f)
        val gap = barW * 0.9f
        val left = center.x - (3 * barW + 2 * gap) / 2f
        for (i in 0 until 3) {
            val wave = if (moving) 0.45f + 0.55f * ((sin(phase + i * 1.3f) + 1f) * 0.5f) else if (i == 1) 0.6f else 0.4f
            val barH = minDim * 0.22f * wave
            drawRoundRect(
                color = Color.White.copy(alpha = (0.26f + 0.14f * wave) * dim),
                topLeft = Offset(left + i * (barW + gap), center.y - barH / 2f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}
