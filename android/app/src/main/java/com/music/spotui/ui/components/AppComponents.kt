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

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.vibes.Vibes
import kotlin.math.min

@Composable
fun Loader() {
    Column(
        Modifier.fillMaxSize().themedBackground(AppBackground),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(45.dp),
            color = AppPalette
        )
    }

}

/** Delay before showing the loading spinner and "Loading playback" badge so fast starts stay seamless. */
internal const val PLAYBACK_LOADING_DELAY_MS = 500L

/**
 * Delays showing a playback loading indicator by [delayMs]. Returns false whenever [loading]
 * clears before the delay elapses or [resetKey] changes to another track.
 */
@Composable
internal fun rememberDelayedPlaybackLoading(
    loading: Boolean,
    resetKey: Any?,
    delayMs: Long = PLAYBACK_LOADING_DELAY_MS,
): Boolean {
    val long = remember(resetKey) { mutableStateOf(false) }
    LoadingDelay(loading, long, delayMs)
    return loading && long.value
}

/** Sets [long] once [loading] has lasted [delayMs], and clears it when it ends. A new [long] starts anew. */
@Composable
internal fun LoadingDelay(loading: Boolean, long: MutableState<Boolean>, delayMs: Long = PLAYBACK_LOADING_DELAY_MS) {
    LaunchedEffect(loading, long, delayMs) {
        if (loading) kotlinx.coroutines.delay(delayMs)
        long.value = loading
    }
}

/**
 * Renders the transport control's play, pause and cancellable loading states. [starting] shows
 * pause as soon as a start is asked for, before the delayed [loading] ring appears; [waiting]
 * selects the ring for a wait for a connection.
 */
@Composable
internal fun PlaybackTransportGlyph(
    loading: Boolean,
    playing: Boolean,
    tint: Color,
    size: Dp,
    stroke: Dp,
    starting: Boolean = false,
    waiting: Boolean = false,
) {
    // The change between play and pause follows the animation chosen in Vibes.
    com.music.spotui.vibes.VibeTransportGlyph(
        loading = loading,
        playing = playing,
        tint = tint,
        size = size,
        stroke = stroke,
        starting = starting,
        waiting = waiting,
    )
}

/**
 * A bar that follows the finger horizontally. The track is drawn on a canvas:
 * an inactive line across the width, an active line up to the played fraction,
 * and a small dot only while dragging. [valueProvider] is read inside the draw pass. A [drawSignal]
 * draws the line again by itself, and [onWidthPx] is told the width it was drawn at.
 */
@Composable
internal fun CustomSlider(
    modifier: Modifier = Modifier,
    valueProvider: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    activeColor: Color = AppPalette,
    inactiveColor: Color = ZiroOutline.copy(alpha = 0.58f),
    drawSignal: DrawInvalidationSignal? = null,
    onWidthPx: ((Float) -> Unit)? = null,
) {
    val draggingState = remember { mutableStateOf(false) }
    val span = valueRange.endInclusive - valueRange.start
    // The line starts on the right in a right-to-left layout, as Now Playing's seek bar does.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)

    // Single non-zero-height node in its own display-list layer: progress ticks read valueProvider
    // strictly inside the draw pass, so nothing recomposes or re-measures and dirty bounds stay tight.
    Spacer(
        modifier = modifier
            .height(4.dp)
            .redrawnAlone(room = 2.dp)
            .pointerInput(valueRange, rtl) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun updateFromX(x: Float) {
                        val fraction = (x / size.width.toFloat()).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
                        currentOnValueChange(valueRange.start + fraction * span)
                    }
                    down.consume()
                    draggingState.value = true
                    updateFromX(down.position.x)
                    drag(down.id) { change ->
                        change.consume()
                        updateFromX(change.position.x)
                    }
                    draggingState.value = false
                    currentOnValueChangeFinished()
                }
            }
            .drawBehindOptionalSignal(drawSignal) {
                onWidthPx?.invoke(size.width)
                val fraction = ((valueProvider() - valueRange.start) / span).coerceIn(0f, 1f)
                val y = min(0.75.dp.toPx(), size.height)
                val start = if (rtl) size.width else 0f
                val x = if (rtl) size.width * (1f - fraction) else size.width * fraction
                drawLine(
                    color = inactiveColor,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 0.65.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = activeColor,
                    start = Offset(start, y),
                    end = Offset(x, y),
                    strokeWidth = 0.85.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                if (draggingState.value) {
                    drawCircle(
                        color = activeColor,
                        radius = 1.5.dp.toPx(),
                        center = Offset(x, y),
                    )
                }
            },
    )
}


@Composable
fun Snackbar(showMessage : String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(LookUi.round(4f))
            .themedBackground(Color.White),
        contentAlignment = Alignment.Center
    ){
        Text(
            fontWeight = FontWeight.W500,
            fontSize = 14.sp,
            color = Color.Black,
            text = showMessage
        )
    }
}
