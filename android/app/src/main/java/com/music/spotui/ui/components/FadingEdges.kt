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

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor

/** How far into a sideways-scrolling row its edge fades reach. */
val FadingEdgeLength = 28.dp

/**
 * Fades a sideways-scrolling row out at each end where more of it waits: at the start once it
 * has been scrolled, and at the end while more follows. Each fade grows with the distance left to
 * scroll, so a row resting at its start has no fade there. The scroll position is read while
 * drawing, so scrolling does not recompose the row. Place it before `horizontalScroll`.
 *
 * When neither end needs a fade, content is drawn directly with no offscreen layer. When one or
 * both ends fade, content is recorded into a display-list layer, the unfaded middle is drawn
 * directly, and only the narrow edge strips are composited offscreen.
 */
fun Modifier.horizontalFadingEdges(scroll: ScrollState, length: Dp = FadingEdgeLength): Modifier =
    horizontalFadingEdges(length) { fade ->
        val before = (scroll.value / fade).coerceIn(0f, 1f)
        val after = ((scroll.maxValue - scroll.value) / fade).coerceIn(0f, 1f)
        packStrengths(before, after)
    }

/**
 * [horizontalFadingEdges] for a lazy row: the start fade grows while the first item scrolls away,
 * and the end fade shrinks as the last item comes fully into view.
 */
fun Modifier.horizontalFadingEdges(list: LazyListState, length: Dp = FadingEdgeLength): Modifier =
    horizontalFadingEdges(length) { fade ->
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull()
        val before = if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / fade).coerceIn(0f, 1f)
        val after = when {
            last == null -> 0f
            last.index < info.totalItemsCount - 1 -> 1f
            // Item offsets start after the leading padding; the trailing padding is not content.
            else -> ((last.offset + last.size - (info.viewportEndOffset - info.afterContentPadding)) / fade).coerceIn(0f, 1f)
        }
        packStrengths(before, after)
    }

/**
 * Fades the top and bottom edges of a tall vertically scrolling area by [topFraction] and
 * [bottomFraction] of its height. Only the top and bottom strips are composited offscreen so the
 * unfaded middle draws directly without allocating a full-height offscreen surface.
 */
internal fun Modifier.verticalFadingEdges(topFraction: Float, bottomFraction: Float): Modifier = drawWithCache {
    val content = obtainGraphicsLayer()
    val topEdge = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val bottomEdge = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val width = ceil(size.width).toInt()
    val topHeight = (size.height * topFraction).coerceAtLeast(0f)
    val bottomHeight = (size.height * bottomFraction).coerceAtLeast(0f)
    val topEnd = ceil(topHeight).toInt()
    val bottomStart = floor(size.height - bottomHeight)
    val bottomEdgeHeight = ceil(size.height - bottomStart).toInt()
    val topBrush = if (topHeight > 0f) {
        Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = topHeight)
    } else null
    val bottomBrush = if (bottomHeight > 0f) {
        val localStart = (size.height - bottomHeight) - bottomStart
        Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = localStart, endY = size.height - bottomStart)
    } else null
    onDrawWithContent {
        if (width <= 0 || size.height <= 0f || (topBrush == null && bottomBrush == null)) {
            drawContent()
            return@onDrawWithContent
        }
        if (topEnd >= bottomStart) {
            drawContent()
            return@onDrawWithContent
        }
        content.record { this@onDrawWithContent.drawContent() }
        val midTop = if (topBrush != null) topEnd.toFloat() else 0f
        val midBottom = if (bottomBrush != null) bottomStart else size.height
        if (midBottom > midTop) {
            clipRect(top = midTop, bottom = midBottom) { drawLayer(content) }
        }
        if (topBrush != null && topEnd > 0) {
            topEdge.record(IntSize(width, topEnd)) {
                drawLayer(content)
                drawRect(brush = topBrush, blendMode = BlendMode.DstIn)
            }
            drawLayer(topEdge)
        }
        if (bottomBrush != null && bottomEdgeHeight > 0) {
            bottomEdge.record(IntSize(width, bottomEdgeHeight)) {
                translate(top = -bottomStart) { drawLayer(content) }
                drawRect(brush = bottomBrush, blendMode = BlendMode.DstIn)
            }
            translate(top = bottomStart) { drawLayer(bottomEdge) }
        }
    }
}

private fun Modifier.horizontalFadingEdges(
    length: Dp,
    strengths: (fadePx: Float) -> Long,
): Modifier = drawWithCache {
    val content = obtainGraphicsLayer()
    val leftEdge = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val rightEdge = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val fade = length.toPx().coerceAtMost(size.width / 3f)
    val width = ceil(size.width).toInt()
    val height = ceil(size.height).toInt()
    val leftWidth = ceil(fade).toInt()
    val rightStart = floor(size.width - fade)
    val rightWidth = ceil(size.width - rightStart).toInt()
    val rightLocalStart = (size.width - fade) - rightStart
    val rightLocalEnd = size.width - rightStart
    val fullLeftBrush = if (fade > 0f) edgeBrush(1f, 0f, fade, atRight = false) else null
    val fullRightBrush = if (fade > 0f) edgeBrush(1f, rightLocalStart, rightLocalEnd, atRight = true) else null
    onDrawWithContent {
        if (fade <= 0f || width <= 0 || height <= 0 || leftWidth <= 0 || rightWidth <= 0 || leftWidth >= rightStart) {
            drawContent()
            return@onDrawWithContent
        }
        val packed = strengths(fade)
        val start = unpackBefore(packed)
        val end = unpackAfter(packed)
        if (start <= 0f && end <= 0f) {
            drawContent()
            return@onDrawWithContent
        }
        // In a right-to-left layout the start of the row is on the right.
        val rtl = layoutDirection == LayoutDirection.Rtl
        val leftStrength = if (rtl) end else start
        val rightStrength = if (rtl) start else end
        val midLeft = if (leftStrength > 0f) leftWidth.toFloat() else 0f
        val midRight = if (rightStrength > 0f) rightStart else size.width
        content.record { this@onDrawWithContent.drawContent() }
        if (midRight > midLeft) {
            clipRect(left = midLeft, right = midRight) { drawLayer(content) }
        }
        if (leftStrength > 0f) {
            val brush = if (leftStrength >= 1f) fullLeftBrush!! else edgeBrush(leftStrength, 0f, fade, atRight = false)
            leftEdge.record(IntSize(leftWidth, height)) {
                drawLayer(content)
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
            drawLayer(leftEdge)
        }
        if (rightStrength > 0f) {
            val brush = if (rightStrength >= 1f) fullRightBrush!! else edgeBrush(rightStrength, rightLocalStart, rightLocalEnd, atRight = true)
            rightEdge.record(IntSize(rightWidth, height)) {
                translate(left = -rightStart) { drawLayer(content) }
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
            translate(left = rightStart) { drawLayer(rightEdge) }
        }
    }
}

/** Builds an eased alpha mask brush without intermediate collection allocations. */
private fun edgeBrush(strength: Float, startX: Float, endX: Float, atRight: Boolean): Brush {
    val edgeAlpha = 1f - strength
    val nearAlpha = 1f - strength * 0.82f
    val farAlpha = 1f - strength * 0.38f
    return if (atRight) {
        Brush.horizontalGradient(
            0f to Color.Black,
            0.4f to Color.Black.copy(alpha = farAlpha),
            0.7f to Color.Black.copy(alpha = nearAlpha),
            1f to Color.Black.copy(alpha = edgeAlpha),
            startX = startX,
            endX = endX,
        )
    } else {
        Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = edgeAlpha),
            0.3f to Color.Black.copy(alpha = nearAlpha),
            0.6f to Color.Black.copy(alpha = farAlpha),
            1f to Color.Black,
            startX = startX,
            endX = endX,
        )
    }
}

private fun packStrengths(before: Float, after: Float): Long =
    (before.toRawBits().toLong() shl 32) or (after.toRawBits().toLong() and 0xFFFF_FFFFL)

private fun unpackBefore(packed: Long): Float = Float.fromBits((packed ushr 32).toInt())

private fun unpackAfter(packed: Long): Float = Float.fromBits((packed and 0xFFFF_FFFFL).toInt())
