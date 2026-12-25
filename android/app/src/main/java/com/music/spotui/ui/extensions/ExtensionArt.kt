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
package com.music.spotui.ui.extensions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.alongText
import kotlin.math.PI
import kotlin.math.sin

/**
 * Drawn artwork for the Extensions screens: icon glyphs for known extensions and
 * built-in sources, featured-card illustrations, chevrons and the drag handle.
 * Everything is vector drawing, so it stays sharp at any size and needs no assets.
 */

/** Direction of a [Chevron]. Left and right change places in a layout that runs from right to left. */
internal enum class ChevronDirection { Left, Right, Down, Up }

/** Thin rounded chevron used for back, disclosure and expand affordances. */
@Composable
internal fun Chevron(
    direction: ChevronDirection,
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.15f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path()
        when (direction) {
            ChevronDirection.Right -> { path.moveTo(w * 0.35f, h * 0.15f); path.lineTo(w * 0.70f, h * 0.5f); path.lineTo(w * 0.35f, h * 0.85f) }
            ChevronDirection.Left -> { path.moveTo(w * 0.65f, h * 0.15f); path.lineTo(w * 0.30f, h * 0.5f); path.lineTo(w * 0.65f, h * 0.85f) }
            ChevronDirection.Down -> { path.moveTo(w * 0.15f, h * 0.35f); path.lineTo(w * 0.5f, h * 0.70f); path.lineTo(w * 0.85f, h * 0.35f) }
            ChevronDirection.Up -> { path.moveTo(w * 0.15f, h * 0.65f); path.lineTo(w * 0.5f, h * 0.30f); path.lineTo(w * 0.85f, h * 0.65f) }
        }
        alongText { drawPath(path, color, style = stroke) }
    }
}

/** Two short rounded lines, the hold-and-drag affordance of the play order list. */
@Composable
internal fun DragHandle(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = h * 0.09f
        listOf(0.38f, 0.62f).forEach { y ->
            drawLine(color, Offset(w * 0.2f, h * y), Offset(w * 0.8f, h * y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** Which drawn glyph an extension or built-in source uses. */
internal enum class ExtensionGlyph { Lossless, Video, Offline, Bolt, Saved, Lyrics, None }

internal fun glyphFor(id: String): ExtensionGlyph {
    val key = id.lowercase()
    return when {
        "monochrome" in key || "flac" in key || "lossless" in key || "qobuz" in key || "tidal" in key ->
            ExtensionGlyph.Lossless
        "youtube" in key -> ExtensionGlyph.Video
        "noteburner" in key -> ExtensionGlyph.Offline
        "direct" in key -> ExtensionGlyph.Bolt
        "download" in key || "saved" in key || "local" in key -> ExtensionGlyph.Saved
        "lyric" in key -> ExtensionGlyph.Lyrics
        else -> ExtensionGlyph.None
    }
}

/** Draws [glyph] in white, centred, filling about half of the canvas. */
internal fun DrawScope.drawGlyph(glyph: ExtensionGlyph, ink: Color = Color.White) {
    val w = size.width
    val h = size.height
    val c = Offset(w / 2f, h / 2f)
    when (glyph) {
        ExtensionGlyph.Lossless -> {
            // Symmetric waveform: seven rounded bars.
            val heights = listOf(0.18f, 0.34f, 0.52f, 0.62f, 0.52f, 0.34f, 0.18f)
            val bar = w * 0.062f
            val gap = w * 0.034f
            val total = heights.size * bar + (heights.size - 1) * gap
            var x = c.x - total / 2f
            heights.forEach { f ->
                val bh = h * f
                drawRoundRect(ink, Offset(x, c.y - bh / 2f), Size(bar, bh), CornerRadius(bar / 2f))
                x += bar + gap
            }
        }
        ExtensionGlyph.Video -> {
            // Rounded play triangle inside a soft ring.
            drawCircle(ink.copy(alpha = 0.22f), radius = w * 0.30f, center = c)
            val p = Path().apply {
                moveTo(c.x - w * 0.09f, c.y - h * 0.15f)
                lineTo(c.x + w * 0.16f, c.y)
                lineTo(c.x - w * 0.09f, c.y + h * 0.15f)
                close()
            }
            drawPath(p, ink)
            drawPath(p, ink, style = Stroke(width = w * 0.05f, join = StrokeJoin.Round))
        }
        ExtensionGlyph.Offline -> {
            // Arrow into a tray.
            val s = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawLine(ink, Offset(c.x, h * 0.24f), Offset(c.x, h * 0.58f), strokeWidth = s.width, cap = StrokeCap.Round)
            val head = Path().apply {
                moveTo(c.x - w * 0.14f, h * 0.45f); lineTo(c.x, h * 0.59f); lineTo(c.x + w * 0.14f, h * 0.45f)
            }
            drawPath(head, ink, style = s)
            val tray = Path().apply {
                moveTo(w * 0.26f, h * 0.60f); lineTo(w * 0.26f, h * 0.74f); lineTo(w * 0.74f, h * 0.74f); lineTo(w * 0.74f, h * 0.60f)
            }
            drawPath(tray, ink, style = s)
        }
        ExtensionGlyph.Bolt -> {
            val p = Path().apply {
                moveTo(w * 0.56f, h * 0.18f)
                lineTo(w * 0.30f, h * 0.55f)
                lineTo(w * 0.48f, h * 0.55f)
                lineTo(w * 0.42f, h * 0.82f)
                lineTo(w * 0.70f, h * 0.43f)
                lineTo(w * 0.52f, h * 0.43f)
                close()
            }
            drawPath(p, ink)
            drawPath(p, ink, style = Stroke(width = w * 0.03f, join = StrokeJoin.Round))
        }
        ExtensionGlyph.Saved -> {
            // A phone outline with a note.
            val s = Stroke(width = w * 0.06f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(ink, Offset(w * 0.32f, h * 0.2f), Size(w * 0.36f, h * 0.6f), CornerRadius(w * 0.07f), style = s)
            drawCircle(ink, radius = w * 0.055f, center = Offset(w * 0.46f, h * 0.58f))
            drawLine(ink, Offset(w * 0.51f, h * 0.58f), Offset(w * 0.51f, h * 0.38f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
            drawLine(ink, Offset(w * 0.51f, h * 0.38f), Offset(w * 0.58f, h * 0.42f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
        }
        ExtensionGlyph.Lyrics -> {
            val s = w * 0.065f
            listOf(0.36f to 0.5f, 0.5f to 0.36f, 0.64f to 0.44f).forEach { (y, len) ->
                drawLine(ink, Offset(w * 0.26f, h * y), Offset(w * (0.26f + len), h * y), strokeWidth = s, cap = StrokeCap.Round)
            }
        }
        ExtensionGlyph.None -> Unit
    }
}

/** App-icon background: the brand colour as a soft diagonal gradient with a top sheen. */
internal fun DrawScope.drawIconBackground(brand: Color, corner: Float) {
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(lerp(brand, Color.White, 0.22f), brand, lerp(brand, Color.Black, 0.35f)),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        cornerRadius = CornerRadius(corner),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = size.height * 0.5f),
        cornerRadius = CornerRadius(corner),
    )
}

/**
 * Featured-card illustration for an extension. [variant] picks a second composition
 * for the preview tiles on the detail page. Drawn in white and brand tints over the
 * card's own gradient.
 */
@Composable
internal fun FeaturedArtwork(id: String, brand: Color, variant: Int = 0, modifier: Modifier = Modifier) {
    val glyph = glyphFor(id)
    Canvas(modifier = modifier) {
        when (glyph) {
            ExtensionGlyph.Lossless -> if (variant == 0) drawWaves(brand) else drawSpectrum(brand)
            ExtensionGlyph.Video -> if (variant == 0) drawTileCollage(brand) else drawPlayStack(brand)
            ExtensionGlyph.Offline -> if (variant == 0) drawOfflineStack(brand) else drawSpectrum(brand)
            else -> drawWaves(brand)
        }
    }
}

/** Layered sine waves flowing across the card. */
private fun DrawScope.drawWaves(brand: Color) {
    val w = size.width
    val h = size.height
    for (layer in 0 until 5) {
        val path = Path()
        val amp = h * (0.10f + layer * 0.035f)
        val base = h * (0.50f + (layer - 2) * 0.06f)
        val freq = 1.4f + layer * 0.25f
        val phase = layer * 0.9f
        var x = 0f
        path.moveTo(0f, base)
        while (x <= w) {
            val y = base + amp * sin((x / w) * freq * 2f * PI.toFloat() + phase)
            path.lineTo(x, y)
            x += 6f
        }
        drawPath(
            path,
            Color.White.copy(alpha = 0.10f + layer * 0.07f),
            style = Stroke(width = (2f + layer * 1.2f).dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** Spectrum analyser bars along the bottom. */
private fun DrawScope.drawSpectrum(brand: Color) {
    val w = size.width
    val h = size.height
    val count = 22
    val bar = w / (count * 1.6f)
    for (i in 0 until count) {
        val f = 0.25f + 0.6f * ((sin(i * 0.7f) + 1f) / 2f) * (1f - i / (count * 1.6f))
        val bh = h * f
        drawRoundRect(
            Color.White.copy(alpha = 0.25f + 0.5f * (1f - i / count.toFloat())),
            Offset(i * bar * 1.6f + bar * 0.3f, h - bh - h * 0.06f),
            Size(bar, bh),
            CornerRadius(bar / 2f),
        )
    }
}

/** Tilted grid of rounded tiles, like a wall of album covers. */
private fun DrawScope.drawTileCollage(brand: Color) {
    val w = size.width
    val h = size.height
    val tile = w * 0.22f
    val gap = tile * 0.14f
    rotate(-12f, pivot = Offset(w * 0.6f, h * 0.5f)) {
        for (row in -1..3) {
            for (col in 0..4) {
                val x = w * 0.18f + col * (tile + gap) + (row % 2) * tile * 0.5f
                val y = row * (tile + gap)
                val shade = ((row * 5 + col) % 4) / 4f
                drawRoundRect(
                    brush = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.30f - shade * 0.15f), Color.White.copy(alpha = 0.08f)),
                        start = Offset(x, y),
                        end = Offset(x + tile, y + tile),
                    ),
                    topLeft = Offset(x, y),
                    size = Size(tile, tile),
                    cornerRadius = CornerRadius(tile * 0.18f),
                )
            }
        }
    }
    // One highlighted tile with a play glyph.
    val big = w * 0.28f
    val o = Offset(w * 0.62f, h * 0.30f)
    drawRoundRect(Color.White, o, Size(big, big), CornerRadius(big * 0.2f))
    withTransform({ translate(o.x, o.y) }) {
        val p = Path().apply {
            moveTo(big * 0.40f, big * 0.32f); lineTo(big * 0.70f, big * 0.5f); lineTo(big * 0.40f, big * 0.68f); close()
        }
        drawPath(p, brand)
    }
}

/** Stack of cards with play buttons, for the second preview tile. */
private fun DrawScope.drawPlayStack(brand: Color) {
    val w = size.width
    val h = size.height
    for (i in 0 until 4) {
        val y = h * (0.12f + i * 0.2f)
        drawRoundRect(Color.White.copy(alpha = 0.16f + i * 0.05f), Offset(w * 0.08f, y), Size(w * 0.84f, h * 0.15f), CornerRadius(h * 0.04f))
        drawRoundRect(Color.White.copy(alpha = 0.5f), Offset(w * 0.12f, y + h * 0.025f), Size(h * 0.1f, h * 0.1f), CornerRadius(h * 0.02f))
        drawRoundRect(Color.White.copy(alpha = 0.6f), Offset(w * 0.12f + h * 0.14f, y + h * 0.045f), Size(w * 0.4f, h * 0.025f), CornerRadius(h * 0.012f))
        drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(w * 0.12f + h * 0.14f, y + h * 0.085f), Size(w * 0.25f, h * 0.02f), CornerRadius(h * 0.01f))
    }
}

/** Phone with a check-marked download list, for offline extensions. */
private fun DrawScope.drawOfflineStack(brand: Color) {
    val w = size.width
    val h = size.height
    val pw = w * 0.42f
    val ph = h * 0.86f
    val p = Offset(w * 0.52f, h * 0.10f)
    drawRoundRect(Color.White.copy(alpha = 0.18f), p, Size(pw, ph), CornerRadius(pw * 0.14f))
    for (i in 0 until 4) {
        val y = p.y + ph * (0.12f + i * 0.19f)
        drawRoundRect(Color.White.copy(alpha = 0.45f), Offset(p.x + pw * 0.1f, y), Size(pw * 0.2f, pw * 0.2f), CornerRadius(pw * 0.04f))
        drawRoundRect(Color.White.copy(alpha = 0.55f), Offset(p.x + pw * 0.36f, y + pw * 0.04f), Size(pw * 0.4f, pw * 0.05f), CornerRadius(pw * 0.025f))
        val cx = p.x + pw * 0.84f
        val cy = y + pw * 0.1f
        drawCircle(Color.White, radius = pw * 0.07f, center = Offset(cx, cy))
        val tick = Path().apply {
            moveTo(cx - pw * 0.035f, cy); lineTo(cx - pw * 0.008f, cy + pw * 0.03f); lineTo(cx + pw * 0.04f, cy - pw * 0.03f)
        }
        drawPath(tick, brand, style = Stroke(width = pw * 0.02f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    // Big download arrow on the left.
    withTransform({ translate(w * 0.06f, h * 0.22f) }) {
        val s = w * 0.36f
        drawCircle(Color.White.copy(alpha = 0.2f), radius = s / 2f, center = Offset(s / 2f, s / 2f))
        val st = Stroke(width = s * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(Color.White, Offset(s / 2f, s * 0.25f), Offset(s / 2f, s * 0.66f), strokeWidth = st.width, cap = StrokeCap.Round)
        val head = Path().apply { moveTo(s * 0.33f, s * 0.52f); lineTo(s / 2f, s * 0.68f); lineTo(s * 0.67f, s * 0.52f) }
        drawPath(head, Color.White, style = st)
    }
}
