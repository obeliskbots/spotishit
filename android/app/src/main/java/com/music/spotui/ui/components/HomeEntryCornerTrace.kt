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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.delay

/**
 * Animated outline drawn around the Home entry card. A dashed rounded
 * rectangle with seven strokes of increasing width travels once around the
 * card over 1.5 s, after which the strokes fade out over 350 ms. The sequence
 * starts when the composable enters composition.
 *
 * The strokes are drawn in a layer that is just as large as the band they form
 * and travels with it. The system then draws only that part of the window again
 * in each frame, while the page below is still loading, and the fade needs an
 * offscreen buffer of that size instead of one for the whole window.
 */
/** Plays once per process so returning to Home from another tab does not re-run the entry trace. */
private var homeEntryTracePlayed = false

@Composable
fun HomeEntryCornerTrace() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val shouldPlay = remember {
        if (homeEntryTracePlayed || com.music.spotui.vibes.Vibes.reducedMotion(context)) {
            false
        } else {
            homeEntryTracePlayed = true
            true
        }
    }
    if (!shouldPlay) return
    val visible = remember { mutableStateOf(true) }
    val lap = remember { Animatable(0f) }
    val opacity = remember { Animatable(1f) }
    val scratch = remember { TraceScratch() }

    LaunchedEffect(Unit) {
        lap.animateTo(1f, tween(durationMillis = 1500, easing = LinearEasing))
        delay(100)
        opacity.animateTo(0f, tween(durationMillis = 350))
        visible.value = false
    }

    if (visible.value) {
        Layout(
            content = { Canvas(Modifier) { drawCornerTrace(lap.value, scratch) } },
            modifier = Modifier.fillMaxSize(),
        ) { strokes, constraints ->
            layout(constraints.maxWidth, constraints.maxHeight) {
                val band = scratch.band(lap.value, constraints.maxWidth, constraints.maxHeight, this@Layout)
                strokes.first().measure(Constraints.fixed(band.width, band.height)).placeWithLayer(band.left, band.top) {
                    clip = true
                    alpha = opacity.value
                }
            }
        }
    }
}

/** The outline that the strokes follow in a window of one size, and where on it they are. */
private class TraceScratch {
    val phases = FloatArray(TRACE_COLORS.size)
    val dashPattern = FloatArray(2)
    private val path = android.graphics.Path()
    private val point = FloatArray(2)

    var inset = 0f
        private set
    var width = 1f
        private set
    var height = 1f
        private set
    var radius = 0f
        private set

    /** The part of the window that the strokes cover. */
    var band = IntRect.Zero
        private set

    /**
     * Places the strokes for the travel fraction [progress] in a window of [windowWidth] by
     * [windowHeight] pixels and returns the part of it that they cover. Each stroke starts its dash
     * pattern at a different offset, so the group moves as one band.
     */
    fun band(progress: Float, windowWidth: Int, windowHeight: Int, density: Density): IntRect = with(density) {
        inset = 5.dp.toPx()
        width = (windowWidth - inset * 2f).coerceAtLeast(1f)
        height = (windowHeight - inset * 2f).coerceAtLeast(1f)
        radius = 26.dp.toPx().coerceAtMost(minOf(width, height) / 2f)
        val perimeter = (((width + height) - 4f * radius) * 2f + 6.2831855f * radius).coerceAtLeast(1f)
        val dash = perimeter * 0.018f
        val gap = perimeter * 0.011f
        for (index in TRACE_COLORS.indices) {
            phases[index] = (-progress * perimeter) + (TRACE_COLORS.lastIndex - index) * gap
        }
        dashPattern[0] = dash
        dashPattern[1] = (perimeter - dash).coerceAtLeast(1f)
        val margin = ((TRACE_COLORS.lastIndex * 0.17f + 1.4f) / 2f + 4f).dp.toPx()
        bounds(perimeter, dash, margin).also { band = it }
    }

    /**
     * Bounds of the dashes of all strokes, widened by [margin]. The outline is measured on the same
     * rounded-rectangle path the canvas strokes, which starts at the lower end of the left edge and
     * runs clockwise, and each stroke's dash begins where its pattern [phases] place it along that
     * path.
     */
    private fun bounds(perimeter: Float, dash: Float, margin: Float): IntRect {
        path.reset()
        path.addRoundRect(inset, inset, inset + width, inset + height, radius, radius, android.graphics.Path.Direction.CW)
        val measure = android.graphics.PathMeasure(path, false)
        val length = measure.length.coerceAtLeast(1f)
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        val samples = 12
        for (phase in phases) {
            // The dash starts where the pattern position, distance plus phase, wraps to zero.
            val begin = ((-phase) % perimeter + perimeter) % perimeter
            for (step in 0..samples) {
                val distance = ((begin + dash * step / samples) % length + length) % length
                measure.getPosTan(distance, point, null)
                left = minOf(left, point[0])
                top = minOf(top, point[1])
                right = maxOf(right, point[0])
                bottom = maxOf(bottom, point[1])
            }
        }
        return IntRect(
            floor(left - margin).toInt(), floor(top - margin).toInt(),
            ceil(right + margin).toInt(), ceil(bottom + margin).toInt(),
        )
    }
}

/** Colours of the seven strokes, from the thinnest at the back of the band to the widest at the front. */
private val TRACE_COLORS = listOf(
    Color(611976981),
    Color(1432226326),
    Color(2289962268L),
    Color(3015121198L),
    Color(3758045264L),
    Color(4294930818L),
    Color(4294951626L),
)

/**
 * Draws the seven dashed strokes into the band that [scratch] last placed. Reading [progress] here
 * has the strokes drawn again whenever they move.
 */
private fun DrawScope.drawCornerTrace(@Suppress("UNUSED_PARAMETER") progress: Float, scratch: TraceScratch) {
    val band = scratch.band
    translate(-band.left.toFloat(), -band.top.toFloat()) {
        TRACE_COLORS.forEachIndexed { index, color ->
            drawRoundRect(
                color = color,
                topLeft = Offset(scratch.inset, scratch.inset),
                size = Size(scratch.width, scratch.height),
                cornerRadius = CornerRadius(scratch.radius),
                style = Stroke(
                    width = (index * 0.17f + 1.4f).dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(
                        scratch.dashPattern,
                        scratch.phases[index],
                    ),
                ),
            )
        }
    }
}
