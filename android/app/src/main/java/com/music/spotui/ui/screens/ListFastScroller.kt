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
package com.music.spotui.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Lists shorter than this many songs get no thumb. */
internal const val FAST_SCROLL_MIN_ROWS = 100

/** How long the thumb stays after the list stops moving. */
private const val FAST_SCROLL_IDLE_MS = 3_000L

private val THUMB_HEIGHT = 48.dp
private val THUMB_WIDTH = 5.dp
private val THUMB_WIDTH_HELD = 8.dp
private val THUMB_TOUCH = 32.dp
private val THUMB_EDGE = 4.dp

/**
 * Estimates how far a song list has scrolled, in pixels of its whole content, from the items on
 * screen. The items before the songs (the find bar and the header) are remembered at the size
 * they were last laid out at; every song row is taken to be as tall as the last one seen, which
 * holds for these lists, whose rows all have one height.
 */
internal class ListScrollEstimate(private val listState: LazyListState, private val leadItems: Int) {
    private val leadSizes = IntArray(leadItems.coerceAtLeast(0))
    private var rowSize = 0

    private fun learn() {
        val items = listState.layoutInfo.visibleItemsInfo
        for (index in items.indices) {
            val item = items[index]
            if (item.index < leadItems) leadSizes[item.index] = item.size
            else if (item.size > 0) rowSize = item.size
        }
    }

    private fun leadBefore(index: Int): Int {
        var sum = 0
        for (i in 0 until index.coerceAtMost(leadItems)) sum += leadSizes[i]
        return sum
    }

    /** Pixels the list can scroll in all; 0 until a song row has been seen. */
    private fun range(): Float {
        val info = listState.layoutInfo
        if (rowSize <= 0) return 0f
        val content = leadBefore(leadItems).toFloat() + (info.totalItemsCount - leadItems).coerceAtLeast(0) * rowSize.toFloat() +
            info.afterContentPadding + info.beforeContentPadding
        return (content - info.viewportSize.height).coerceAtLeast(0f)
    }

    /** How far the list has scrolled, 0 at the top and 1 at the end. */
    fun fraction(): Float {
        learn()
        val items = listState.layoutInfo.visibleItemsInfo
        if (items.isEmpty()) return 0f
        val range = range()
        if (range <= 0f) return 0f
        val first = items[0]
        val before = if (first.index < leadItems) leadBefore(first.index) else leadBefore(leadItems) + (first.index - leadItems) * rowSize
        return ((before - first.offset) / range).coerceIn(0f, 1f)
    }

    /** Moves the list to [fraction] of its whole length, at the next layout. */
    fun scrollTo(fraction: Float) {
        val range = range()
        if (range <= 0f) return
        var target = fraction.coerceIn(0f, 1f) * range
        for (i in 0 until leadItems) {
            val size = leadSizes[i]
            if (target < size) {
                listState.requestScrollToItem(i, target.roundToInt())
                return
            }
            target -= size
        }
        val total = listState.layoutInfo.totalItemsCount
        val rows = target / rowSize
        val index = (leadItems + rows.toInt()).coerceAtMost((total - 1).coerceAtLeast(0))
        val offset = ((rows - rows.toInt()) * rowSize).roundToInt()
        listState.requestScrollToItem(index, offset)
    }
}

/**
 * A scroll thumb on the right edge of a long song list: a thin rounded bar that appears while the
 * list moves and fades out [FAST_SCROLL_IDLE_MS] after it stops. Dragging the thumb moves through
 * the whole list, and the thumb widens while it is held. Shown only for lists of at least
 * [FAST_SCROLL_MIN_ROWS] songs.
 *
 * [leadItems] is the number of list items before the first song; [top] and [bottom] keep the
 * thumb clear of the top bar and of the player and navigation at the bottom.
 */
@Composable
internal fun BoxScope.ListFastScroller(
    listState: LazyListState,
    rows: Int,
    leadItems: Int,
    top: Dp,
    bottom: Dp,
) {
    if (rows < FAST_SCROLL_MIN_ROWS) return
    val estimate = remember(listState, leadItems) { ListScrollEstimate(listState, leadItems) }
    var held by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    // While the thumb is held it follows the finger, not the estimate, so it never lags or jitters.
    var heldFraction by remember { mutableFloatStateOf(0f) }
    val moving = listState.isScrollInProgress
    LaunchedEffect(moving, held) {
        if (moving || held) {
            visible = true
        } else {
            delay(FAST_SCROLL_IDLE_MS)
            visible = false
        }
    }
    val shown by animateFloatAsState(if (visible) 1f else 0f, tween(if (visible) 140 else 420), label = "thumb")
    val width by animateDpAsState(if (held) THUMB_WIDTH_HELD else THUMB_WIDTH, tween(160), label = "thumbWidth")
    val density = LocalDensity.current
    // While a find field is in use its row is taller than the top bar, so the thumb starts below it.
    val clearance = if (PlaylistFindState.isActive()) {
        maxOf(top, with(density) { WindowInsets.statusBars.getTop(this).toDp() } + FIND_ROW_IN_USE)
    } else {
        top
    }

    BoxWithConstraints(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = clearance, bottom = bottom)
            .fillMaxHeight()
            .width(THUMB_TOUCH),
    ) {
        val travel = with(density) { (maxHeight - THUMB_HEIGHT).toPx() }.coerceAtLeast(1f)
        fun position(): Float = if (held) heldFraction else estimate.fraction()
        Box(
            modifier = Modifier
                .offset { IntOffset(0, (position() * travel).roundToInt()) }
                .size(THUMB_TOUCH, THUMB_HEIGHT)
                .then(
                    if (visible) {
                        Modifier.pointerInput(estimate, travel) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    heldFraction = estimate.fraction()
                                    held = true
                                },
                                onDragEnd = { held = false },
                                onDragCancel = { held = false },
                            ) { change, delta ->
                                change.consume()
                                heldFraction = (heldFraction + delta / travel).coerceIn(0f, 1f)
                                estimate.scrollTo(heldFraction)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier
                    .padding(end = THUMB_EDGE)
                    .size(width, THUMB_HEIGHT)
                    .graphicsLayer { alpha = shown }
                    .background(Color.White.copy(alpha = if (held) 0.78f else 0.42f), RoundedCornerShape(50)),
            )
        }
    }
}
