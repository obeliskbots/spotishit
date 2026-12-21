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
package com.music.spotui.quality

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang

/**
 * Now Playing's quality badge: a glyph and the [tier]'s word, then the [source], all in the
 * source's [color]. A lower tier shows a dot and the source alone. The lossless check's [mark]
 * adds a seal after a verified tier's word, or a warning and "Lossy" when the audio came from a
 * lossy source: after the tier's word, or in place of the dot. A change of tier or source slides
 * the new badge in.
 */
@Composable
fun QualityBadge(
    tier: QualityTier,
    mark: QualityMark,
    source: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.5.sp,
) {
    val shown by animateColorAsState(color, tween(320), label = "qualityBadgeColor")
    AnimatedContent(
        targetState = tier to source,
        transitionSpec = {
            (fadeIn(tween(260, delayMillis = 70)) + slideInVertically(tween(300, easing = FastOutSlowInEasing)) { it / 2 }) togetherWith
                (fadeOut(tween(150)) + slideOutVertically(tween(220)) { -it / 2 }) using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.CenterStart,
        label = "qualityBadge",
        modifier = modifier,
    ) { (shownTier, shownSource) ->
        val markSize = with(LocalDensity.current) { (fontSize * 1.1f).toDp() }
        val separator: @Composable () -> Unit = {
            Text(
                text = "  ·  ",
                color = shown.copy(alpha = 0.5f),
                fontSize = fontSize,
                maxLines = 1,
                softWrap = false,
            )
        }
        val lossyWord: @Composable () -> Unit = {
            Text(
                text = Lang.t("Lossy"),
                color = shown,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (shownTier == QualityTier.NONE) {
                if (mark == QualityMark.LOSSY) {
                    QualityMarkIcon(QualityMark.LOSSY, shown, Modifier.size(markSize))
                } else {
                    Spacer(Modifier.size(6.dp).clip(CircleShape).background(shown))
                }
            } else {
                QualityGlyph(shownTier, shown, Modifier.size(width = 15.dp, height = 11.dp))
            }
            Spacer(Modifier.width(if (shownTier == QualityTier.NONE && mark == QualityMark.LOSSY) 4.dp else 6.dp))
            if (shownTier == QualityTier.NONE && mark == QualityMark.LOSSY) {
                lossyWord()
                separator()
            }
            if (shownTier != QualityTier.NONE) {
                Text(
                    text = Lang.t(shownTier.label),
                    color = shown,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
                if (mark == QualityMark.VERIFIED) {
                    Spacer(Modifier.width(4.dp))
                    QualityMarkIcon(QualityMark.VERIFIED, shown, Modifier.size(markSize))
                }
                if (mark == QualityMark.LOSSY) {
                    Spacer(Modifier.width(8.dp))
                    QualityMarkIcon(QualityMark.LOSSY, shown, Modifier.size(markSize))
                    Spacer(Modifier.width(4.dp))
                    lossyWord()
                }
                separator()
            }
            Text(
                text = shownSource,
                color = if (shownTier == QualityTier.NONE) shown else shown.copy(alpha = 0.8f),
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The glyph of [tier]: waveform bars for lossless tiers, headphones for High, arcs for Atmos. */
@Composable
fun QualityGlyph(tier: QualityTier, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawQualityGlyph(tier, color) }
}

private fun DrawScope.drawQualityGlyph(tier: QualityTier, color: Color) {
    val w = size.width
    val h = size.height
    when (tier) {
        QualityTier.LOSSLESS, QualityTier.HI_RES -> {
            // The same waveform the store uses for lossless extensions; Hi-Res adds a seventh bar.
            val heights = if (tier == QualityTier.HI_RES) {
                listOf(0.34f, 0.70f, 1f, 0.56f, 0.82f, 0.46f, 0.66f)
            } else {
                listOf(0.36f, 0.72f, 1f, 0.58f, 0.82f, 0.44f)
            }
            val step = w / heights.size
            val stroke = (step * 0.56f).coerceAtMost(h * 0.22f)
            heights.forEachIndexed { i, f ->
                val x = step * (i + 0.5f)
                val half = (h - stroke) * f / 2f
                drawLine(color, Offset(x, h / 2f - half), Offset(x, h / 2f + half), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
        QualityTier.HIGH -> {
            val s = minOf(w, h)
            val left = (w - s) / 2f
            val stroke = s * 0.13f
            drawArc(
                color, startAngle = 180f, sweepAngle = 180f, useCenter = false,
                topLeft = Offset(left + stroke, stroke), size = androidx.compose.ui.geometry.Size(s - stroke * 2, s - stroke * 1.2f),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            val cup = androidx.compose.ui.geometry.Size(s * 0.26f, s * 0.42f)
            val radius = androidx.compose.ui.geometry.CornerRadius(s * 0.1f)
            drawRoundRect(color, Offset(left + stroke * 0.4f, s * 0.52f), cup, radius)
            drawRoundRect(color, Offset(left + s - stroke * 0.4f - cup.width, s * 0.52f), cup, radius)
        }
        QualityTier.ATMOS -> {
            val c = Offset(w / 2f, h / 2f)
            val stroke = h * 0.12f
            drawCircle(color, radius = h * 0.13f, center = c)
            for (r in listOf(h * 0.32f, h * 0.5f)) {
                drawArc(color, -50f, 100f, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(stroke, cap = StrokeCap.Round))
                drawArc(color, 130f, 100f, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        QualityTier.NONE -> drawCircle(color, radius = minOf(w, h) * 0.3f)
    }
}

/** What the lossless check adds to a quality label: nothing, a verified seal or a lossy-source warning. */
enum class QualityMark {
    /** The check has not run, was unsure, or has nothing to add. */
    NONE,

    /** The check confirmed the lossless (or Hi-Res) tier. */
    VERIFIED,

    /** The check found that the audio was made from a lossy file. */
    LOSSY,
}

/**
 * The icon of [mark] in [color]: a scalloped seal with a check cut out of it for
 * [QualityMark.VERIFIED], a rounded triangle with an exclamation mark cut out of it for
 * [QualityMark.LOSSY], nothing for [QualityMark.NONE]. It is drawn once and does not animate.
 */
@Composable
fun QualityMarkIcon(mark: QualityMark, color: Color, modifier: Modifier = Modifier) {
    if (mark == QualityMark.NONE) return
    // The cut-out strokes clear pixels of this small layer only, so whatever is behind the badge
    // shows through them.
    Canvas(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        if (mark == QualityMark.VERIFIED) drawVerifiedSeal(color) else drawLossyWarning(color)
    }
}

private fun DrawScope.drawVerifiedSeal(color: Color) {
    val s = minOf(size.width, size.height)
    val cx = size.width / 2f
    val cy = size.height / 2f
    // A circle whose radius rises and falls eight times around it.
    val seal = Path()
    val steps = 96
    for (i in 0..steps) {
        val a = (i.toFloat() / steps) * (2f * Math.PI).toFloat()
        val r = s * (0.445f + 0.055f * kotlin.math.cos(8f * a))
        val x = cx + r * kotlin.math.cos(a - (Math.PI / 2).toFloat())
        val y = cy + r * kotlin.math.sin(a - (Math.PI / 2).toFloat())
        if (i == 0) seal.moveTo(x, y) else seal.lineTo(x, y)
    }
    seal.close()
    drawPath(seal, color)
    val check = Path().apply {
        moveTo(cx - s * 0.20f, cy + s * 0.01f)
        lineTo(cx - s * 0.06f, cy + s * 0.15f)
        lineTo(cx + s * 0.21f, cy - s * 0.13f)
    }
    drawPath(check, Color.Black, style = Stroke(s * 0.115f, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = BlendMode.Clear)
}

private fun DrawScope.drawLossyWarning(color: Color) {
    val s = minOf(size.width, size.height)
    val left = (size.width - s) / 2f
    val top = (size.height - s) / 2f
    val corner = s * 0.09f
    // The triangle is inset by half the rounding stroke so its rounded corners stay inside.
    val triangle = Path().apply {
        moveTo(left + s * 0.5f, top + s * 0.10f + corner)
        lineTo(left + s * 0.94f - corner, top + s * 0.88f - corner / 2f)
        lineTo(left + s * 0.06f + corner, top + s * 0.88f - corner / 2f)
        close()
    }
    drawPath(triangle, color)
    drawPath(triangle, color, style = Stroke(corner * 2f, join = StrokeJoin.Round))
    val bar = s * 0.105f
    drawLine(Color.Black, Offset(left + s * 0.5f, top + s * 0.40f), Offset(left + s * 0.5f, top + s * 0.60f), strokeWidth = bar, cap = StrokeCap.Round, blendMode = BlendMode.Clear)
    drawCircle(Color.Black, radius = bar * 0.62f, center = Offset(left + s * 0.5f, top + s * 0.76f), blendMode = BlendMode.Clear)
}
