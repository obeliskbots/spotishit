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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Animated outline drawn around the Home entry card. A dashed rounded
 * rectangle with seven strokes of increasing width travels once around the
 * card over 1.5 s, after which the strokes fade out over 350 ms. The sequence
 * starts when the composable enters composition.
 *
 * The fade is not applied to a layer around the whole canvas. A layer with
 * partial alpha is drawn through a full-window offscreen buffer on every frame
 * of the fade, and the graphics driver keeps that buffer (about 19 MB at
 * 1080x2400) in its cache for a while afterwards. The fade uses a layer that
 * covers only the band of strokes instead, so overlapping strokes fade as one
 * group without a full-window buffer.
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
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCornerTrace(lap.value, opacity.value, scratch)
        }
    }
}

private class TraceScratch {
    val phases = FloatArray(TRACE_COLORS.size)
    val dashPattern = FloatArray(2)
    val paint = Paint()
    val path = android.graphics.Path()
    val point = FloatArray(2)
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
 * Draws the seven dashed strokes. [progress] is the travel fraction from 0 to
 * 1; each stroke starts its dash pattern at a different offset so the group
 * moves as one band. While [opacity] is below 1 the strokes are drawn at full
 * strength into a layer limited to the band's bounds, and the layer is
 * composited with [opacity].
 */
private fun DrawScope.drawCornerTrace(progress: Float, opacity: Float, scratch: TraceScratch) {
    val inset = 5.dp.toPx()
    val doubleInset = inset * 2f
    val width = (size.width - doubleInset).coerceAtLeast(1f)
    val height = (size.height - doubleInset).coerceAtLeast(1f)
    val radius = 26.dp.toPx().coerceAtMost(minOf(width, height) / 2f)
    val perimeter = (((width + height) - 4f * radius) * 2f + 6.2831855f * radius).coerceAtLeast(1f)
    val dash = perimeter * 0.018f
    val gap = perimeter * 0.011f
    val phases = scratch.phases
    for (index in TRACE_COLORS.indices) {
        phases[index] = (-progress * perimeter) + (TRACE_COLORS.lastIndex - index) * gap
    }
    scratch.dashPattern[0] = dash
    scratch.dashPattern[1] = (perimeter - dash).coerceAtLeast(1f)
    val strokes = {
        TRACE_COLORS.forEachIndexed { index, color ->
            drawRoundRect(
                color = color,
                topLeft = Offset(inset, inset),
                size = Size(width, height),
                cornerRadius = CornerRadius(radius),
                style = Stroke(
                    width = (index * 0.17f + 1.4f).dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(
                        scratch.dashPattern,
                        phases[index],
                    ),
                ),
            )
        }
    }
    if (opacity >= 1f) {
        strokes()
        return
    }
    if (opacity <= 0f) return
    val margin = ((TRACE_COLORS.lastIndex * 0.17f + 1.4f) / 2f + 4f).dp.toPx()
    val bounds = traceBandBounds(inset, width, height, radius, perimeter, dash, phases, margin, scratch)
    scratch.paint.alpha = opacity
    drawIntoCanvas { canvas ->
        canvas.saveLayer(bounds, scratch.paint)
        strokes()
        canvas.restore()
    }
}

/**
 * Bounds of the dashes of all strokes, widened by [margin]. The outline is
 * measured on the same rounded-rectangle path the canvas strokes, which starts
 * at the lower end of the left edge and runs clockwise, and each stroke's dash
 * begins where its pattern [phases] place it along that path.
 */
private fun traceBandBounds(
    inset: Float,
    width: Float,
    height: Float,
    radius: Float,
    perimeter: Float,
    dash: Float,
    phases: FloatArray,
    margin: Float,
    scratch: TraceScratch,
): Rect {
    val path = scratch.path
    path.reset()
    path.addRoundRect(inset, inset, inset + width, inset + height, radius, radius, android.graphics.Path.Direction.CW)
    val measure = android.graphics.PathMeasure(path, false)
    val length = measure.length.coerceAtLeast(1f)
    val point = scratch.point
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
    return Rect(left - margin, top - margin, right + margin, bottom + margin)
}
