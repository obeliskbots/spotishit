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

package com.music.spotui.vibes

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.songCard
import com.music.spotui.ui.components.songLight
import kotlin.math.min

/** The cover colour drawn on the Now Playing bar samples while nothing is playing. */
internal val SampleSong = Color(0xFFB03A5B)

/**
 * A small picture of the bottom of a screen in [look]: a few tiles, the mini player and the tab
 * bar, so every bar choice shows what it would look like. [song] is the colour of the song's cover;
 * without [page] only the bars are drawn, over whatever is there.
 */
internal fun DrawScope.drawBars(look: Looks.Look, p: IntArray, nav: Boolean, mini: Boolean, zoom: Boolean = false, song: Color = SampleSong, page: Boolean = true) {
    val l = Looks.sane(look)
    val classic = l.classic()
    val w = size.width
    val h = size.height
    val u = w / 100f * (if (zoom) 1.35f else 1f)
    val bg = Color(p[0])
    val raised = Color(p[2])
    val text = Color(p[4])
    val text2 = Color(p[5])
    val accent = Color(p[6])
    val highlight = Color(p[8])
    val corners = if (classic) 1f else l.f(Looks.CORNERS)
    if (page) drawRect(bg)
    // Something colourful behind the bars, so glass has something to show.
    if (page) drawCircle(Brush.radialGradient(listOf(lerp(accent, highlight, 0.5f).copy(alpha = 0.55f), Color.Transparent), center = Offset(w * 0.3f, h * 0.78f), radius = w * 0.45f), w * 0.45f, Offset(w * 0.3f, h * 0.78f))
    if (!zoom && page) {
        for (row in 0 until 3) for (col in 0 until 2) {
            drawRoundRect(raised, Offset(u * (8 + col * 44), u * (8 + row * 14)), Size(u * 40, u * 10), CornerRadius(u * 1.6f * corners))
        }
    }
    val layout = if (classic) Looks.DOCKED else l.i(Looks.NAV_LAYOUT)
    val navMaterial = if (classic) Looks.CLEAR else l.i(Looks.NAV_MATERIAL)
    val docked = layout == Looks.DOCKED
    val split = layout == Looks.SPLIT
    val navH = u * 17
    val side = if (docked) 0f else u * 7
    val navTop = h - navH - (if (docked) 0f else u * (4 + l.f(Looks.NAV_LIFT) * 0.2f))
    val orb = if (split) navH else 0f
    val navRect = Rect(side, navTop, w - side - (if (split) orb + u * 3 else 0f), navTop + navH)
    val navRadius = if (docked) 0f else navH / 2 * (if (classic) 1f else l.f(Looks.NAV_ROUND))
    val miniShape = if (classic) Looks.CARD else l.i(Looks.MINI_SHAPE)
    val miniH = u * 14
    val miniTop = navTop - miniH - (if (miniShape == Looks.DOCK && docked) 0f else u * 2.5f)
    if (navMaterial == Looks.CLEAR || !nav) {
        drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.92f)), startY = miniTop - u * 10, endY = h), Offset(0f, miniTop - u * 10), Size(w, h - miniTop + u * 10))
    }
    if (mini) {
        val material = if (classic) Looks.CLEAR else l.i(Looks.MINI_MATERIAL)
        val miniSide = when {
            miniShape == Looks.DOCK -> 0f
            docked -> u * 4
            else -> side
        }
        val rect = Rect(miniSide, miniTop, w - miniSide, miniTop + miniH)
        val radius = when (miniShape) {
            Looks.PILL -> miniH / 2
            Looks.DOCK -> 0f
            else -> min(miniH / 2, u * 2.4f * corners)
        }
        val mode = l.i(Looks.MINI_COLOUR)
        val corner = CornerRadius(radius)
        if (mode == Looks.SONG_GLOW) {
            val light = songLight(song)
            for (k in 3 downTo 1) {
                val out = u * 1.7f * k
                drawRoundRect(light.copy(alpha = 0.16f), Offset(rect.left - out, rect.top - out), Size(rect.width + out * 2, rect.height + out * 2), CornerRadius(radius + out))
            }
        }
        if (material == Looks.CLEAR) {
            drawRoundRect(raised, rect.topLeft, rect.size, corner)
            val side = if (mode == Looks.SONG_FULL) songCard(song, bg) else lerp(raised, bg, 0.6f)
            val middle = when (mode) {
                Looks.SONG_OFF -> side
                Looks.SONG_FULL -> side
                else -> lerp(side, song, 0.62f)
            }
            drawRoundRect(Brush.horizontalGradient(listOf(side, middle, side), startX = rect.left, endX = rect.right), rect.topLeft, rect.size, corner)
        } else {
            drawMaterial(rect, radius, material, p, u)
            if (mode != Looks.SONG_OFF) {
                val card = songCard(song, bg)
                val colours = if (mode == Looks.SONG_FULL) listOf(card.copy(alpha = 0.85f), card.copy(alpha = 0.75f)) else listOf(card.copy(alpha = 0.16f), card.copy(alpha = 0.58f), card.copy(alpha = 0.16f))
                drawRoundRect(Brush.horizontalGradient(colours, startX = rect.left, endX = rect.right), rect.topLeft, rect.size, corner)
            }
        }
        if (mode == Looks.SONG_GLOW) drawRoundRect(songLight(song), rect.topLeft, rect.size, corner, style = Stroke(width = u * 0.9f))
        val art = miniH - u * 4.4f
        val artLeft = rect.left + (if (miniShape == Looks.PILL) u * 3f else u * 2.2f)
        drawRoundRect(songLight(song), Offset(artLeft, rect.top + u * 2.2f), Size(art, art), CornerRadius(if (miniShape == Looks.PILL) art / 2 else u * 1.2f * corners))
        drawRoundRect(text.copy(alpha = 0.85f), Offset(artLeft + art + u * 3, rect.top + u * 3.8f), Size(u * 30, u * 2.2f), CornerRadius(u))
        drawRoundRect(text2.copy(alpha = 0.7f), Offset(artLeft + art + u * 3, rect.top + u * 8f), Size(u * 20, u * 2f), CornerRadius(u))
        val px = rect.right - u * 9
        val py = rect.center.y
        drawPath(Path().apply { moveTo(px, py - u * 2.6f); lineTo(px + u * 4.4f, py); lineTo(px, py + u * 2.6f); close() }, text)
    }
    if (nav) {
        drawMaterial(navRect, navRadius, navMaterial, p, u)
        if (split) drawMaterial(Rect(w - side - orb, navTop, w - side, navTop + navH), orb / 2, navMaterial, p, u)
        val count = if (split) 2 else 3
        val indicator = if (classic) Looks.NONE else l.i(Looks.NAV_INDICATOR)
        val onAccent = !classic && l.i(Looks.NAV_COLOR) == 3 && indicator == Looks.CAPSULE
        val cy = navTop + navH / 2
        for (i in 0 until count + (if (split) 1 else 0)) {
            val cx = if (split && i == count) w - side - orb / 2 else navRect.left + navRect.width * (i + 0.5f) / count
            if (i == 0) {
                when (indicator) {
                    Looks.CAPSULE -> drawRoundRect(if (onAccent) accent else accent.copy(alpha = 0.28f), Offset(cx - u * 8, cy - u * 5), Size(u * 16, u * 10), CornerRadius(u * 5))
                    Looks.DOT -> drawCircle(accent, u * 1.2f, Offset(cx, cy + u * 5.4f))
                    Looks.LINE -> drawRoundRect(accent, Offset(cx - u * 5, navTop + u * 1.2f), Size(u * 10, u * 1.4f), CornerRadius(u))
                    Looks.GLOW -> drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.55f), Color.Transparent), center = Offset(cx, cy), radius = u * 10), u * 10, Offset(cx, cy))
                }
            }
            val color = when {
                i != 0 -> text2
                onAccent -> bg
                else -> text
            }
            drawCircle(color, u * 2.4f, Offset(cx, cy - (if (indicator == Looks.DOT && i == 0) u * 0.8f else 0f)))
        }
    }
}

/** Fills a bar of [rect] in one of the materials of [Looks.MATERIALS]. */
private fun DrawScope.drawMaterial(rect: Rect, radius: Float, material: Int, p: IntArray, u: Float) {
    val corner = CornerRadius(radius)
    when (material) {
        Looks.SOLID -> drawRoundRect(Color(p[1]), rect.topLeft, rect.size, corner)
        Looks.GLASSY -> {
            drawRoundRect(Color.White.copy(alpha = 0.14f), rect.topLeft, rect.size, corner)
            drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.Transparent), startY = rect.top, endY = rect.center.y), rect.topLeft, rect.size, corner)
            drawRoundRect(Color.White.copy(alpha = 0.42f), rect.topLeft, rect.size, corner, style = Stroke(width = u * 0.7f))
        }
        Looks.TINTED -> drawRoundRect(lerp(Color(p[2]), Color(p[6]), 0.28f), rect.topLeft, rect.size, corner)
        Looks.OUTLINE -> {
            drawRoundRect(Color(p[0]), rect.topLeft, rect.size, corner)
            drawRoundRect(Color(p[4]).copy(alpha = 0.45f), rect.topLeft, rect.size, corner, style = Stroke(width = u * 0.8f))
        }
        else -> Unit
    }
}

/** Two cards and a cover with corners scaled by [scale]. */
internal fun DrawScope.drawCornerSample(scale: Float, p: IntArray) {
    val w = size.width
    val r = CornerRadius(w * 0.09f * scale)
    drawRoundRect(Color(p[2]), Offset.Zero, Size(w, w * 0.42f), r)
    drawRoundRect(lerp(Color(p[6]), Color(p[8]), 0.4f), Offset(0f, w * 0.54f), Size(w * 0.42f, w * 0.42f), r)
    drawRoundRect(Color(p[2]), Offset(w * 0.54f, w * 0.54f), Size(w * 0.46f, w * 0.42f), r)
}

/** Two cards in one of the card styles: solid, glass or outline. */
internal fun DrawScope.drawSurfaceSample(kind: Int, p: IntArray, corners: Float) {
    val w = size.width
    val h = size.height
    drawCircle(Brush.radialGradient(listOf(lerp(Color(p[6]), Color(p[8]), 0.5f).copy(alpha = 0.7f), Color.Transparent), center = Offset(w * 0.7f, h * 0.35f), radius = w * 0.5f), w * 0.5f, Offset(w * 0.7f, h * 0.35f))
    val r = CornerRadius(w * 0.07f * corners)
    for (k in 0 until 2) {
        val top = Offset(w * 0.14f, h * (0.18f + k * 0.36f))
        val sz = Size(w * 0.72f, h * 0.28f)
        when (kind) {
            0 -> drawRoundRect(Color(p[2]), top, sz, r)
            1 -> {
                drawRoundRect(Color.White.copy(alpha = 0.13f), top, sz, r)
                drawRoundRect(Color.White.copy(alpha = 0.38f), top, sz, r, style = Stroke(width = 1.dp.toPx()))
            }
            else -> drawRoundRect(Color(p[4]).copy(alpha = 0.55f), top, sz, r, style = Stroke(width = 1.2.dp.toPx()))
        }
    }
}

/** A small calendar, for seasonal choices outside the holidays. */
internal fun DrawScope.drawCalendar(color: Color) {
    val stroke = Stroke(width = size.minDimension * 0.08f, cap = StrokeCap.Round)
    drawRoundRect(color, Offset(size.width * 0.1f, size.height * 0.18f), Size(size.width * 0.8f, size.height * 0.72f), CornerRadius(size.minDimension * 0.12f), style = stroke)
    drawLine(color, Offset(size.width * 0.1f, size.height * 0.4f), Offset(size.width * 0.9f, size.height * 0.4f), stroke.width)
    drawLine(color, Offset(size.width * 0.32f, size.height * 0.08f), Offset(size.width * 0.32f, size.height * 0.26f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(size.width * 0.68f, size.height * 0.08f), Offset(size.width * 0.68f, size.height * 0.26f), stroke.width, StrokeCap.Round)
}

/** A crossed-out circle, for None and Off. */
internal fun DrawScope.drawNone(color: Color) {
    val stroke = size.minDimension * 0.09f
    drawCircle(color, size.minDimension * 0.45f, style = Stroke(width = stroke))
    drawLine(color, Offset(size.width * 0.2f, size.height * 0.8f), Offset(size.width * 0.8f, size.height * 0.2f), stroke, StrokeCap.Round)
}

/** A small white picture for each part, used on the part chips. */
internal fun DrawScope.drawPartIcon(part: Part) {
    val w = size.width
    val white = Color.White
    val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
    when (part) {
        Part.BACKGROUND -> {
            drawCircle(white, w * 0.44f, style = stroke)
            drawArc(white, 180f, 180f, useCenter = true, topLeft = Offset(w * 0.06f, w * 0.06f), size = Size(w * 0.88f, w * 0.88f))
        }
        Part.COLOURS -> {
            drawCircle(Color(0xFFFF6B6B), w * 0.22f, Offset(w * 0.3f, w * 0.34f))
            drawCircle(Color(0xFF4ECDC4), w * 0.22f, Offset(w * 0.7f, w * 0.34f))
            drawCircle(Color(0xFFFFD166), w * 0.22f, Offset(w * 0.5f, w * 0.7f))
        }
        Part.DESIGNS -> {
            drawRoundRect(white, Offset(w * 0.06f, w * 0.06f), Size(w * 0.4f, w * 0.88f), CornerRadius(w * 0.12f))
            drawRoundRect(white, Offset(w * 0.58f, w * 0.06f), Size(w * 0.36f, w * 0.36f), CornerRadius(w * 0.1f), style = stroke)
            drawRoundRect(white, Offset(w * 0.58f, w * 0.58f), Size(w * 0.36f, w * 0.36f), CornerRadius(w * 0.1f), style = stroke)
        }
        Part.FONT -> {
            drawPath(Path().apply { moveTo(w * 0.1f, w * 0.88f); lineTo(w * 0.42f, w * 0.12f); lineTo(w * 0.74f, w * 0.88f) }, white, style = Stroke(w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawLine(white, Offset(w * 0.23f, w * 0.6f), Offset(w * 0.61f, w * 0.6f), w * 0.11f)
            drawCircle(white, w * 0.1f, Offset(w * 0.9f, w * 0.82f))
        }
        Part.LIBRARY_LAYOUT -> listOf(0.2f, 0.5f, 0.8f).forEach {
            drawRoundRect(white, Offset(w * 0.04f, w * (it - 0.11f)), Size(w * 0.22f, w * 0.22f), CornerRadius(w * 0.05f))
            drawLine(white, Offset(w * 0.42f, w * it), Offset(w * 0.94f, w * it), w * 0.1f, StrokeCap.Round)
        }
        Part.LIBRARY_COVERS -> {
            drawCircle(white, w * 0.21f, Offset(w * 0.25f, w * 0.25f))
            drawRect(white, Offset(w * 0.56f, w * 0.06f), Size(w * 0.38f, w * 0.38f), style = stroke)
            drawRoundRect(white, Offset(w * 0.06f, w * 0.56f), Size(w * 0.38f, w * 0.38f), CornerRadius(w * 0.14f), style = stroke)
            drawPath(Path().apply { moveTo(w * 0.75f, w * 0.52f); lineTo(w * 0.96f, w * 0.75f); lineTo(w * 0.75f, w * 0.98f); lineTo(w * 0.54f, w * 0.75f); close() }, white)
        }
        Part.LIBRARY_TOP -> {
            drawLine(white, Offset(w * 0.08f, w * 0.26f), Offset(w * 0.7f, w * 0.26f), w * 0.18f, StrokeCap.Round)
            drawRoundRect(white, Offset(0f, w * 0.58f), Size(w * 0.44f, w * 0.32f), CornerRadius(w * 0.16f))
            drawRoundRect(white, Offset(w * 0.56f, w * 0.58f), Size(w * 0.4f, w * 0.32f), CornerRadius(w * 0.16f), style = Stroke(width = w * 0.09f))
        }
        Part.LIBRARY_BACKDROP, Part.BACKDROP -> {
            drawRoundRect(white, Offset(w * 0.14f, w * 0.04f), Size(w * 0.72f, w * 0.92f), CornerRadius(w * 0.16f), style = stroke)
            drawRoundRect(Brush.verticalGradient(listOf(white, white.copy(alpha = 0.1f)), startY = 0f, endY = w * 0.8f), Offset(w * 0.24f, w * 0.14f), Size(w * 0.52f, w * 0.7f), CornerRadius(w * 0.08f))
        }
        Part.TITLE -> {
            drawLine(white, Offset(w * 0.1f, w * 0.34f), Offset(w * 0.9f, w * 0.34f), w * 0.2f, StrokeCap.Round)
            drawLine(white.copy(alpha = 0.6f), Offset(w * 0.1f, w * 0.68f), Offset(w * 0.6f, w * 0.68f), w * 0.12f, StrokeCap.Round)
        }
        Part.SHAPES -> drawRoundRect(white, Offset(w * 0.1f, w * 0.1f), Size(w * 0.8f, w * 0.8f), CornerRadius(w * 0.28f), style = stroke)
        Part.MINI -> {
            drawRoundRect(white, Offset(w * 0.04f, w * 0.26f), Size(w * 0.92f, w * 0.48f), CornerRadius(w * 0.14f), style = stroke)
            drawRect(white, Offset(w * 0.18f, w * 0.38f), Size(w * 0.22f, w * 0.24f))
        }
        Part.TABS -> {
            drawLine(white, Offset(w * 0.04f, w * 0.3f), Offset(w * 0.96f, w * 0.3f), stroke.width, StrokeCap.Round)
            listOf(0.2f, 0.5f, 0.8f).forEach { drawCircle(white, w * 0.1f, Offset(w * it, w * 0.66f)) }
        }
        Part.DECOR -> {
            drawLine(white, Offset(0f, w * 0.18f), Offset(w, w * 0.18f), strokeWidth = w * 0.07f)
            listOf(0.2f, 0.5f, 0.8f).forEachIndexed { i, x ->
                val y = w * (if (i == 1) 0.62f else 0.52f)
                drawLine(white, Offset(w * x, w * 0.18f), Offset(w * x, y - w * 0.12f), strokeWidth = w * 0.06f)
                drawOval(white, Offset(w * x - w * 0.1f, y - w * 0.14f), Size(w * 0.2f, w * 0.3f))
            }
        }
        Part.COVER -> {
            drawCircle(white, w * 0.46f)
            drawCircle(Color.Black.copy(alpha = 0.6f), w * 0.12f)
        }
        Part.LIKE -> {
            val path = Path().apply {
                moveTo(w * 0.5f, w * 0.86f)
                cubicTo(w * -0.05f, w * 0.5f, w * 0.12f, w * 0.05f, w * 0.5f, w * 0.3f)
                cubicTo(w * 0.88f, w * 0.05f, w * 1.05f, w * 0.5f, w * 0.5f, w * 0.86f)
                close()
            }
            drawPath(path, white)
        }
        Part.SEEK -> {
            drawLine(white.copy(alpha = 0.5f), Offset(w * 0.04f, w * 0.5f), Offset(w * 0.96f, w * 0.5f), stroke.width, StrokeCap.Round)
            drawLine(white, Offset(w * 0.04f, w * 0.5f), Offset(w * 0.56f, w * 0.5f), stroke.width, StrokeCap.Round)
            drawCircle(white, w * 0.16f, Offset(w * 0.56f, w * 0.5f))
        }
        Part.LAYOUT -> {
            drawRoundRect(white, Offset(w * 0.06f, w * 0.08f), Size(w * 0.38f, w * 0.38f), CornerRadius(w * 0.08f))
            drawRoundRect(white, Offset(w * 0.56f, w * 0.08f), Size(w * 0.38f, w * 0.38f), CornerRadius(w * 0.08f), style = stroke)
            drawRoundRect(white, Offset(w * 0.06f, w * 0.56f), Size(w * 0.88f, w * 0.36f), CornerRadius(w * 0.08f))
        }
        Part.BUTTONS -> {
            drawCircle(white, w * 0.46f)
            drawPath(Path().apply { moveTo(w * 0.4f, w * 0.3f); lineTo(w * 0.72f, w * 0.5f); lineTo(w * 0.4f, w * 0.7f); close() }, Color.Black)
        }
        Part.CHIPS -> {
            // Two filter pills: the chosen one filled, the other outlined.
            drawRoundRect(white, Offset(0f, w * 0.3f), Size(w * 0.46f, w * 0.4f), CornerRadius(w * 0.2f))
            drawRoundRect(white, Offset(w * 0.56f, w * 0.3f), Size(w * 0.42f, w * 0.4f), CornerRadius(w * 0.2f), style = Stroke(width = w * 0.09f))
        }
    }
}


/** A cross, for Cancel and for clearing the search. */
internal fun DrawScope.drawCross(color: Color) {
    val w = size.width
    val stroke = w * 0.11f
    drawLine(color, Offset(w * 0.22f, w * 0.22f), Offset(w * 0.78f, w * 0.78f), stroke, StrokeCap.Round)
    drawLine(color, Offset(w * 0.78f, w * 0.22f), Offset(w * 0.22f, w * 0.78f), stroke, StrokeCap.Round)
}

/** A magnifying glass. */
internal fun DrawScope.drawSearch(color: Color) {
    val w = size.width
    drawCircle(color, w * 0.29f, Offset(w * 0.42f, w * 0.42f), style = Stroke(width = w * 0.11f))
    drawLine(color, Offset(w * 0.64f, w * 0.64f), Offset(w * 0.86f, w * 0.86f), w * 0.11f, StrokeCap.Round)
}

/** A check mark. */
internal fun DrawScope.drawTick(color: Color) {
    val w = size.width
    val path = Path().apply { moveTo(w * 0.17f, w * 0.53f); lineTo(w * 0.41f, w * 0.76f); lineTo(w * 0.84f, w * 0.27f) }
    drawPath(path, color, style = Stroke(width = w * 0.14f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The Undo arrow turned the other way, for Redo. */
internal fun DrawScope.drawRedo(color: Color) = scale(-1f, 1f) { drawUndo(color) }

/** All colours around a circle, fading to white in the middle, for picking a colour freely. */
internal fun DrawScope.drawColourWheel() {
    val r = size.minDimension / 2
    drawCircle(Brush.sweepGradient((0..6).map { Color(ThemeStore.color(it * 60f % 360f, 0.86f, 1f)) }), r)
    drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), radius = r * 0.92f), r)
}

/** A plus, for adding a font. */
internal fun DrawScope.drawPlus(color: Color) {
    val w = size.width
    drawLine(color, Offset(w * 0.5f, w * 0.14f), Offset(w * 0.5f, w * 0.86f), w * 0.1f, StrokeCap.Round)
    drawLine(color, Offset(w * 0.14f, w * 0.5f), Offset(w * 0.86f, w * 0.5f), w * 0.1f, StrokeCap.Round)
}
