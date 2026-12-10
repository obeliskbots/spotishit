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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Animated outline drawn around the Home entry card. A dashed rounded
 * rectangle with seven strokes of increasing width travels once around the
 * card over 1.5 s, after which the layer fades out over 350 ms. The sequence
 * starts when the composable enters composition.
 */
@Composable
fun HomeEntryCornerTrace() {
    val visible = remember { mutableStateOf(true) }
    val lap = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        lap.animateTo(1f, tween(durationMillis = 1500, easing = LinearEasing))
        delay(100)
        visible.value = false
    }

    AnimatedVisibility(
        visible = visible.value,
        exit = fadeOut(animationSpec = tween(durationMillis = 350)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCornerTrace(lap.value)
        }
    }
}

/**
 * Draws the seven dashed strokes. [progress] is the travel fraction from 0 to
 * 1; each stroke starts its dash pattern at a different offset so the group
 * moves as one band.
 */
private fun DrawScope.drawCornerTrace(progress: Float) {
    val inset = 5.dp.toPx()
    val doubleInset = inset * 2f
    val width = (size.width - doubleInset).coerceAtLeast(1f)
    val height = (size.height - doubleInset).coerceAtLeast(1f)
    val radius = 26.dp.toPx().coerceAtMost(minOf(width, height) / 2f)
    val perimeter = (((width + height) - 4f * radius) * 2f + 6.2831855f * radius).coerceAtLeast(1f)
    val dash = perimeter * 0.018f
    val gap = perimeter * 0.011f
    val colors = listOf(
        Color(611976981),
        Color(1432226326),
        Color(2289962268L),
        Color(3015121198L),
        Color(3758045264L),
        Color(4294930818L),
        Color(4294951626L),
    )
    colors.forEachIndexed { index, color ->
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(width, height),
            cornerRadius = CornerRadius(radius),
            style = Stroke(
                width = (index * 0.17f + 1.4f).dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(dash, (perimeter - dash).coerceAtLeast(1f)),
                    (-progress * perimeter) + (colors.lastIndex - index) * gap,
                ),
            ),
        )
    }
}
