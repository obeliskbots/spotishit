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
package com.music.spotui.wrapped

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.power.PowerMode
import com.music.spotui.ui.components.horizontalFadingEdges
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Motion timings derived from frame-by-frame analysis of the 120 fps reference recording:
 * - Page cross-fade settles over 180 ms (measured ~160 ms from t=3.24 s to 3.40 s).
 * - Staggered sections glide up subtly over 280 ms with 55 ms offsets.
 * - Hero card waves bloom gently over 560 ms as the card lands.
 * - Card border light begins 160 ms after reveal and sweeps clockwise once over 3,400 ms
 *   (measured t=3.40 s to 6.95 s), then settles completely still.
 */
internal object WrappedMotionSpec {
    const val SECTION_SETTLE_MS = 280
    const val CARD_STAGGER_DELAY_MS = 55L
    const val ROWS_STAGGER_DELAY_MS = 110L
    const val WAVE_BLOOM_MS = 560
    const val BORDER_DELAY_MS = 160L
    const val BORDER_SWEEP_MS = 3_400
    const val PRESS_MS = 110

    val SmoothOut = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
}

/**
 * Holds draw-phase animation progress providers for the Wrapped page entrance and one-shot card
 * flourish. Every getter is intended to be read inside `graphicsLayer` or `drawBehind`/`drawWithContent`
 * so animation frames never trigger recomposition.
 */
internal class WrappedMotionState(
    val gridReveal: () -> Float,
    val cardReveal: () -> Float,
    val rowsReveal: () -> Float,
    val waveBloom: () -> Float,
    val borderSweep: () -> Float,
) {
    companion object {
        /** Completely settled state with zero ongoing motion. */
        val Settled = WrappedMotionState(
            gridReveal = { 1f },
            cardReveal = { 1f },
            rowsReveal = { 1f },
            waveBloom = { 1f },
            borderSweep = { 1f },
        )

        /** Deterministic mid-animation snapshot for visual verification tests. */
        fun snapshot(
            reveal: Float = 1f,
            wave: Float = 1f,
            border: Float = 0.45f,
        ) = WrappedMotionState(
            gridReveal = { reveal },
            cardReveal = { reveal },
            rowsReveal = { reveal },
            waveBloom = { wave },
            borderSweep = { border },
        )
    }
}

/**
 * Runs the Wrapped entrance and one-shot card border sweep once per Wrapped tab selection.
 *
 * `rememberSaveable` remembers completion across navigation back-stacks and configuration changes
 * while staying on the Wrapped tab, so returning from a playlist or scrolling never replays it.
 * Under battery saving ([PowerMode.heatFloor] != [ThermalGuard.NONE]), every channel starts at 1
 * immediately and nothing animates.
 */
@Composable
internal fun rememberWrappedMotion(): WrappedMotionState {
    val context = LocalContext.current
    val powerMode by PowerMode.state.collectAsState()
    val still = remember(context, powerMode) { PowerMode.heatFloor(context) != ThermalGuard.NONE }
    var settled by rememberSaveable { mutableStateOf(false) }
    val skip = still || settled

    val grid = remember { Animatable(if (skip) 1f else 0f) }
    val card = remember { Animatable(if (skip) 1f else 0f) }
    val rows = remember { Animatable(if (skip) 1f else 0f) }
    val wave = remember { Animatable(if (skip) 1f else 0f) }
    val border = remember { Animatable(if (skip) 1f else 0f) }

    LaunchedEffect(skip) {
        if (skip) {
            grid.snapTo(1f)
            card.snapTo(1f)
            rows.snapTo(1f)
            wave.snapTo(1f)
            border.snapTo(1f)
            return@LaunchedEffect
        }
        launch {
            grid.animateTo(1f, tween(WrappedMotionSpec.SECTION_SETTLE_MS, easing = WrappedMotionSpec.SmoothOut))
        }
        launch {
            delay(WrappedMotionSpec.CARD_STAGGER_DELAY_MS)
            card.animateTo(1f, tween(WrappedMotionSpec.SECTION_SETTLE_MS, easing = WrappedMotionSpec.SmoothOut))
        }
        launch {
            delay(WrappedMotionSpec.CARD_STAGGER_DELAY_MS)
            wave.animateTo(1f, tween(WrappedMotionSpec.WAVE_BLOOM_MS, easing = FastOutSlowInEasing))
        }
        launch {
            delay(WrappedMotionSpec.ROWS_STAGGER_DELAY_MS)
            rows.animateTo(1f, tween(WrappedMotionSpec.SECTION_SETTLE_MS, easing = WrappedMotionSpec.SmoothOut))
        }
        val sweepJob = launch {
            delay(WrappedMotionSpec.BORDER_DELAY_MS)
            border.animateTo(1f, tween(WrappedMotionSpec.BORDER_SWEEP_MS, easing = LinearEasing))
        }
        sweepJob.join()
        settled = true
    }

    return remember(grid, card, rows, wave, border) {
        WrappedMotionState(
            gridReveal = { grid.value },
            cardReveal = { card.value },
            rowsReveal = { rows.value },
            waveBloom = { wave.value },
            borderSweep = { border.value },
        )
    }
}

/**
 * Applies a draw-phase fade and subtle upward glide (10 dp to 0 dp) from [progress] without
 * recomposing on animation frames.
 */
internal fun Modifier.staggerReveal(
    progress: () -> Float,
    travel: Dp = 10.dp,
): Modifier = graphicsLayer {
    val p = progress().coerceIn(0f, 1f)
    alpha = p
    translationY = (1f - p) * travel.toPx()
}

/**
 * Smooth press scale read strictly in the draw phase (`graphicsLayer`), skipped under battery
 * saving when [still] is true.
 */
@Composable
internal fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f,
    still: Boolean = false,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && !still) pressedScale else 1f,
        animationSpec = tween(durationMillis = if (still) 0 else WrappedMotionSpec.PRESS_MS, easing = FastOutSlowInEasing),
        label = "wrappedPressScale",
    )
    return graphicsLayer {
        val s = scale.value
        scaleX = s
        scaleY = s
    }
}

/**
 * Fades the ends of a sideways-scrolling Wrapped row where more of it waits, with the same eased
 * fade as the other filter and card rows ([horizontalFadingEdges]), over a slightly longer edge.
 */
internal fun Modifier.horizontalScrollFade(
    scrollState: ScrollState,
    edgeWidth: Dp = 34.dp,
): Modifier = horizontalFadingEdges(scrollState, edgeWidth)
