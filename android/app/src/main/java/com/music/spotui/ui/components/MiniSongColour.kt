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

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import kotlin.math.pow

/**
 * The song's colour on the mini player, chosen in the Customize editor. It works for every
 * material: [miniSongTint] is laid over the card under its content, and [miniSongGlow] draws the
 * coloured light around the card.
 */

/** [cover]'s colour as a light: at least fairly bright, and untouched in hue. Grey covers stay grey. */
internal fun songLight(cover: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(cover.toArgb(), hsv)
    if (hsv[1] > 0.12f) hsv[1] = hsv[1].coerceAtLeast(0.45f)
    hsv[2] = hsv[2].coerceAtLeast(0.78f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * [argb] as it is drawn on Now Playing, whose page is dark in every theme: an accent chosen for a
 * light page is lightened, in its own hue, until it stands out there. Other colours are unchanged.
 */
fun brightOnDark(argb: Int): Int {
    if (Color(argb).luminance() >= 0.15f) return argb
    // The colour is made brighter first, which keeps it vivid, and only then paler.
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(argb, hsv)
    while (hsv[2] < 1f || hsv[1] > 0f) {
        if (hsv[2] < 1f) hsv[2] = (hsv[2] + 0.04f).coerceAtMost(1f) else hsv[1] = (hsv[1] - 0.04f).coerceAtLeast(0f)
        val lighter = android.graphics.Color.HSVToColor(hsv)
        if (Color(lighter).luminance() >= 0.3f) return lighter
    }
    return argb
}

/** [accent] for use on Now Playing; see [brightOnDark]. */
internal fun accentOnDark(accent: Color): Color = Color(brightOnDark(accent.toArgb()))

/**
 * [cover]'s colour as a surface under the app's text. On a dark [background] a light cover is
 * darkened, without changing its hue, until white text on it has a contrast of about 4.5 to 1; on
 * a light background it is made pale.
 */
internal fun songCard(cover: Color, background: Color): Color {
    if (background.luminance() > 0.4f) return lerp(cover, Color.White, 0.6f)
    val light = cover.luminance()
    if (light <= DEEPEST_LIGHT) return cover
    // Luminance grows with about the 2.2th power of the channel values.
    val k = (DEEPEST_LIGHT / light).pow(1 / 2.2f)
    return Color(cover.red * k, cover.green * k, cover.blue * k, cover.alpha)
}

/** The highest luminance of a surface that white text is read on. */
private const val DEEPEST_LIGHT = 0.175f

/** Lays the song's colour [tint] over the mini player as strongly as the listener chose. */
internal fun Modifier.miniSongTint(tint: Color, background: Color): Modifier {
    val mode = LookUi.songColour()
    if (LookUi.classicMini()) {
        val middle = when (mode) {
            Looks.SONG_OFF -> background.copy(alpha = 0.72f)
            Looks.SONG_FULL -> songCard(tint, background).copy(alpha = 0.94f)
            else -> songCard(tint, background).copy(alpha = 0.62f)
        }
        val side = if (mode == Looks.SONG_FULL) songCard(tint, background).copy(alpha = 0.86f) else background.copy(alpha = 0.88f)
        val end = if (mode == Looks.SONG_FULL) side else background.copy(alpha = 0.82f)
        return background(Brush.horizontalGradient(listOf(side, middle, end)))
    }
    if (mode == Looks.SONG_OFF) return this
    val glass = LookUi.glassMini()
    val card = songCard(tint, background)
    val colours = when (mode) {
        Looks.SONG_FULL -> listOf(card.copy(alpha = if (glass) 0.62f else 0.92f), card.copy(alpha = if (glass) 0.5f else 0.84f))
        else -> listOf(card.copy(alpha = 0.16f), card.copy(alpha = if (glass) 0.44f else 0.6f), card.copy(alpha = 0.16f))
    }
    return background(Brush.horizontalGradient(colours))
}

/** Draws light in the song's colour around the mini player when the listener chose Glow. */
internal fun Modifier.miniSongGlow(tint: Color): Modifier {
    if (LookUi.songColour() != Looks.SONG_GLOW) return this
    val light = songLight(tint)
    return drawWithCache {
        val corner = LookUi.miniCornerPx(size.width, size.height, density)
        val box = RectF(0f, 0f, size.width, size.height)
        val outline = Path().apply { addRoundRect(box, corner, corner, Path.Direction.CW) }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = light.copy(alpha = 0.55f).toArgb()
            setShadowLayer(18.dp.toPx(), 0f, 0f, light.copy(alpha = 0.95f).toArgb())
        }
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5.dp.toPx()
            color = light.copy(alpha = 0.9f).toArgb()
        }
        onDrawWithContent {
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                // Only the light outside the card is drawn; the card itself may be see-through.
                canvas.save()
                canvas.clipOutPath(outline)
                canvas.drawRoundRect(box, corner, corner, halo)
                canvas.restore()
            }
            drawContent()
            drawIntoCanvas { it.nativeCanvas.drawRoundRect(box, corner, corner, rim) }
        }
    }
}
