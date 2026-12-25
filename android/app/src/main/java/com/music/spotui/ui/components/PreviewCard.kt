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
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.stream.Lang
import kotlinx.coroutines.delay

/** The colours and the timing of the previews card, kept apart from drawing so tests can check them. */
internal object PreviewCardMotion {
    /** One half turn of the running border. */
    const val TURN_MS = 600

    /** Half turns before the border closes. */
    const val TURNS = 2

    /** Time in which the border closes. */
    const val CLOSE_MS = 350

    /** Rest between the closed border and the second card. */
    const val REST_MS = 400L

    /** Time in which the second card turns out from behind the first. */
    const val FAN_MS = 300

    /** The angle of the second card at rest. */
    const val FAN_DEGREES = 8f

    /** The part of the outline by which a running segment is longer than its two ends are apart. */
    private const val STUB = 0.04f

    /** Where a running segment ends, from 0 to 1 half outline, [t] of the way through a half turn. */
    fun head(t: Float): Float = if (t < 0.5f) 1.5f * t else 0.75f + 0.5f * (t - 0.5f)

    /** Where a running segment begins at [t]: it lags behind the head and catches up at the end. */
    fun tail(t: Float): Float = (if (t < 0.5f) t * 2f / 3f else 1f / 3f + (t - 0.5f) * 4f / 3f) - STUB

    /** How much of its half of the outline each segment covers while the border closes. */
    fun closing(p: Float): Float = (1.4f * p - 0.4f * p * p).coerceIn(0f, 1f)

    /**
     * The border colour for a cover whose colour is [cover]: the same hue and strength at one fixed,
     * light tone, so every list has its own colour and all of them stand out equally from the page.
     */
    fun border(cover: Color): Color {
        val hct = FloatArray(3)
        ColorUtils.colorToM3HCT(cover.toArgb(), hct)
        return Color(ColorUtils.M3HCTToColor(hct[0], hct[1].coerceAtMost(MAX_CHROMA), TONE))
    }

    private const val TONE = 82f
    private const val MAX_CHROMA = 48f
}

/**
 * The previews card in the control row of a playlist or album: [cover] on a small upright card
 * with a border in the list's own colour ([tint]) and a second card behind it.
 *
 * When the page opens, two strokes run around the cover, join into the closed border, and the
 * second card then turns out from behind. This plays once for a page: scrolling the row away and
 * back, or returning to the page, shows the finished card. The animation only redraws the card.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PreviewCard(cover: String, tint: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, tween(90), label = "preview press")
    val description = Lang.t("Previews")
    var played by rememberSaveable { mutableStateOf(false) }
    val turn = remember { Animatable(0f) }
    val close = remember { Animatable(if (played) 1f else 0f) }
    val fan = remember { Animatable(if (played) 1f else 0f) }
    val active = rememberAnimationsActive()
    LaunchedEffect(active) {
        if (played) return@LaunchedEffect
        if (!active) {
            // Without motion the finished card shows at once.
            close.snapTo(1f)
            fan.snapTo(1f)
            played = true
            return@LaunchedEffect
        }
        repeat(PreviewCardMotion.TURNS) {
            turn.snapTo(0f)
            turn.animateTo(1f, tween(PreviewCardMotion.TURN_MS, easing = LinearEasing))
        }
        turn.snapTo(0f)
        close.animateTo(1f, tween(PreviewCardMotion.CLOSE_MS, easing = LinearEasing))
        delay(PreviewCardMotion.REST_MS)
        fan.animateTo(1f, tween(PreviewCardMotion.FAN_MS, easing = CubicBezierEasing(0.1f, 0.8f, 0.2f, 1f)))
        played = true
    }
    val border = remember(tint) { PreviewCardMotion.border(tint) }
    val shown by androidx.compose.animation.animateColorAsState(border, tween(250), label = "preview tint")
    Box(
        modifier
            .size(width = 34.dp, height = 40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .drawWithCache {
                val front = Size(28.dp.toPx(), 40.dp.toPx())
                val line = 2.dp.toPx()
                val radius = 5.dp.toPx()
                val outline = cardOutline(front, line / 2f, radius - line / 2f)
                val measure = PathMeasure().apply { setPath(outline, true) }
                val half = measure.length / 2f
                val segment = Path()
                val stroke = Stroke(line, cap = StrokeCap.Round)
                val gapEnd = front.width + line
                val back = Size(22.4.dp.toPx(), 32.dp.toPx())
                val foot = Offset(29.7.dp.toPx(), 36.1.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    val color = shown
                    val closed = close.value
                    if (closed >= 1f) {
                        drawPath(outline, color, style = stroke)
                    } else {
                        val t = turn.value
                        val from = if (closed > 0f) 0f else PreviewCardMotion.tail(t)
                        val to = if (closed > 0f) PreviewCardMotion.closing(closed) else PreviewCardMotion.head(t)
                        segment.reset()
                        for (side in 0..1) {
                            val start = half * (side + from)
                            val end = half * (side + to)
                            // The outline starts at the middle of the left side; a segment that
                            // begins just before that point is taken from the outline's end.
                            if (start < 0f) {
                                measure.getSegment(measure.length + start, measure.length, segment, true)
                                measure.getSegment(0f, end, segment, true)
                            } else {
                                measure.getSegment(start, end, segment, true)
                            }
                        }
                        drawPath(segment, color, style = stroke)
                    }
                    val turned = fan.value
                    if (turned > 0f) {
                        // The card behind turns around its own lower right corner, which lies
                        // behind the front card, and shows only past a thin gap.
                        clipRect(left = gapEnd, right = Float.MAX_VALUE) {
                            rotate(PreviewCardMotion.FAN_DEGREES * turned, pivot = foot) {
                                drawRoundRect(
                                    color,
                                    topLeft = Offset(foot.x - back.width, foot.y - back.height),
                                    size = back,
                                    cornerRadius = CornerRadius(4.dp.toPx()),
                                    alpha = 0.8f,
                                )
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier
                .size(width = 28.dp, height = 40.dp)
                .padding(2.dp)
                .clip(RoundedCornerShape(3.5.dp))
                .background(Color(0x1FFFFFFF)),
        ) {
            GlideImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = LeanArtwork.transform,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** The card's outline, clockwise from the middle of its left side, [inset] inside [size]. */
private fun cardOutline(size: Size, inset: Float, radius: Float): Path = Path().apply {
    val right = size.width - inset
    val bottom = size.height - inset
    val d = radius * 2f
    fun corner(left: Float, top: Float, from: Float) =
        arcTo(androidx.compose.ui.geometry.Rect(left, top, left + d, top + d), from, 90f, false)
    moveTo(inset, size.height / 2f)
    corner(inset, inset, 180f)
    corner(right - d, inset, 270f)
    corner(right - d, bottom - d, 0f)
    corner(inset, bottom - d, 90f)
    close()
}
