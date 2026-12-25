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

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.music.spotui.ui.components.songCard
import com.music.spotui.ui.components.songLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws the drawn backgrounds of Now Playing, from the [cover]'s colour, the theme's [accent] and
 * the [page] colour. [PlayerBackdrop.LIVING] and [PlayerBackdrop.BLUR] show the cover itself and
 * are drawn elsewhere, so they only get the page colour here.
 */
internal fun DrawScope.drawPlayerBackdrop(backdrop: PlayerBackdrop, cover: Color, accent: Color, page: Color) {
    drawRect(page)
    val song = songCard(cover, page)
    val w = size.width
    val h = size.height
    when (backdrop) {
        PlayerBackdrop.GRADIENT ->
            drawRect(Brush.verticalGradient(0f to song, 0.42f to lerp(song, page, 0.45f), 0.92f to page))
        PlayerBackdrop.SPOTLIGHT -> {
            val centre = Offset(w / 2, h * 0.34f)
            val r = max(w, h * 0.5f) * 0.82f
            val light = songLight(cover)
            drawCircle(Brush.radialGradient(0f to light.copy(alpha = 0.62f), 0.45f to song.copy(alpha = 0.42f), 1f to Color.Transparent, center = centre, radius = r), r, centre)
        }
        PlayerBackdrop.DUOTONE -> {
            val end = lerp(accent, Color.Black, 0.45f)
            drawRect(Brush.linearGradient(0f to lerp(song, Color.Black, 0.08f), 1f to end, start = Offset(0f, 0f), end = Offset(w, h)))
            // The lower half is darkened for the title and the controls.
            drawRect(Brush.verticalGradient(0.4f to Color.Transparent, 1f to page.copy(alpha = 0.62f)))
        }
        else -> Unit
    }
}

/**
 * The cover at [url], blurred until only its colours are left, over the whole element and fading
 * into [page] towards the bottom. [reach] is how far down the picture stays clear of that fade, as
 * a fraction of the height. The picture is blurred once in memory at a small size, so showing it
 * costs no more than showing any other picture.
 */
@Composable
internal fun BlurredCover(url: String?, page: Color, reach: Float, modifier: Modifier = Modifier) {
    val picture = rememberPicture(url, SOURCE_PX)
    var shown by remember { mutableStateOf<ImageBitmap?>(null) }
    // The last cover stays until the next one is ready, so a song change never shows an empty page.
    // It goes when the song has none.
    LaunchedEffect(picture, url) {
        if (url.isNullOrBlank()) shown = null
        else if (picture != null) shown = withContext(Dispatchers.Default) { runCatching { softened(picture).asImageBitmap() }.getOrNull() } ?: shown
    }
    Crossfade(shown, modifier, animationSpec = tween(520), label = "Cover") { image ->
        Canvas(Modifier.fillMaxSize()) {
            drawRect(page)
            if (image == null) return@Canvas
            // Cropped to fill, a little larger than the element so the soft edge is outside it.
            val scale = max(size.width / image.width, size.height / image.height) * 1.12f
            val w = (image.width * scale).roundToInt()
            val h = (image.height * scale).roundToInt()
            drawImage(
                image,
                dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ((size.height - h) / 2).roundToInt()),
                dstSize = IntSize(w, h),
                filterQuality = FilterQuality.Medium,
            )
            drawRect(Color.Black.copy(alpha = 0.3f))
            drawRect(Brush.verticalGradient(reach * 0.35f to Color.Transparent, 1f to page.copy(alpha = if (reach < 1f) 1f else 0.6f), endY = size.height * reach.coerceAtMost(1f)))
            if (reach < 1f) drawRect(page, Offset(0f, size.height * reach - 1f))
        }
    }
}

private const val SOURCE_PX = 64

/** [picture] at a small size after three passes of a box blur, which together look like a soft lens. */
internal fun softened(picture: Bitmap): Bitmap {
    val side = 40
    val small = Bitmap.createScaledBitmap(
        if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture, side, side, true,
    ).copy(Bitmap.Config.ARGB_8888, true)
    val pixels = IntArray(side * side)
    small.getPixels(pixels, 0, side, 0, 0, side, side)
    val next = IntArray(side * side)
    repeat(3) {
        blurLines(pixels, next, side, 4)
        blurLines(next, pixels, side, 4)
    }
    small.setPixels(pixels, 0, side, 0, 0, side, side)
    return small
}

/** Averages each pixel of [from] with [radius] neighbours on both sides of its line, and writes the lines of [to] turned by a quarter. */
private fun blurLines(from: IntArray, to: IntArray, side: Int, radius: Int) {
    val count = radius * 2 + 1
    for (y in 0 until side) for (x in 0 until side) {
        var r = 0
        var g = 0
        var b = 0
        for (k in -radius..radius) {
            val c = from[y * side + (x + k).coerceIn(0, side - 1)]
            r += c shr 16 and 255
            g += c shr 8 and 255
            b += c and 255
        }
        to[x * side + y] = (0xFF shl 24) or (r / count shl 16) or (g / count shl 8) or (b / count)
    }
}
