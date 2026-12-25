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

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.Glide
import com.music.spotui.di.Palette
import com.music.spotui.dj.DjUi
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.songCard
import com.music.spotui.ui.theme.AppBackground
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Tint colours of covers shown before, by cover address, so a list that scrolls back has them at once. */
private val tints: MutableMap<String, Color> = Collections.synchronizedMap(
    object : LinkedHashMap<String, Color>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>) = size > 400
    },
)

/** The colour the app takes from the cover at [url], as Now Playing works it out, or [fallback] until it is known. */
@Composable
internal fun rememberCoverColour(url: String?, fallback: Color): Color {
    val context = LocalContext.current
    var colour by remember(url) { mutableStateOf(url?.let { tints[it] }) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank() || colour != null) return@LaunchedEffect
        Palette().extractTintColor(context.applicationContext, url) {
            val tint = Color(DjUi.tint(it.value.toLong()).toULong())
            tints[url] = tint
            colour = tint
        }
    }
    return colour ?: fallback
}

/** The strongest colour of covers shown before, by cover address. */
private val strongest: MutableMap<String, Int> = Collections.synchronizedMap(
    object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > 400
    },
)

/**
 * The strongest colour of the cover at [url], toned to lie behind text on the app's page, or
 * [fallback] toned the same way until it is known or without a cover. Unlike [rememberCoverColour],
 * a cover that is mostly black still gives the colour that stands out on it.
 */
@Composable
internal fun rememberStrongColour(url: String?, fallback: Color): Color {
    val context = LocalContext.current
    var found by remember(url) { mutableStateOf(url?.let { strongest[it] }) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank() || found != null) return@LaunchedEffect
        val colour = withContext(Dispatchers.IO) { loadPicture(context, url, 48)?.let(::strongestColour) } ?: return@LaunchedEffect
        strongest[url] = colour
        found = colour
    }
    return Color(behindText(found ?: fallback.toArgb(), AppBackground.toArgb()))
}

/** The hue that the strong colours of [picture] agree on, or its average grey when it has none. */
internal fun strongestColour(picture: Bitmap): Int {
    val readable = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) ?: return NEUTRAL else picture
    val votes = Array(HUES) { FloatArray(4) }
    var light = 0f
    var pixels = 0
    for (y in 0 until readable.height step 2) for (x in 0 until readable.width step 2) {
        val c = readable.getPixel(x, y)
        val hsv = ThemeStore.hsv(c)
        val weight = (hsv[1] * hsv[2]).let { it * it }
        val sum = votes[(hsv[0] / 360f * HUES).toInt().coerceIn(0, HUES - 1)]
        sum[0] += (c shr 16 and 255) * weight
        sum[1] += (c shr 8 and 255) * weight
        sum[2] += (c and 255) * weight
        sum[3] += weight
        light += hsv[2]
        pixels++
    }
    if (pixels == 0) return NEUTRAL
    // A few strongly coloured pixels are noise; the lines of a drawing on black are enough.
    if (votes.sumOf { it[3].toDouble() } / pixels < 0.008) {
        val grey = (light / pixels * 255).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (grey * 0x010101)
    }
    // Neighbouring hues count for each other, so a colour on the border of two is not split.
    val best = votes.indices.maxBy { votes[it][3] + (votes[(it + 1) % HUES][3] + votes[(it + HUES - 1) % HUES][3]) / 2 }
    val sum = votes[best]
    return (0xFF shl 24) or ((sum[0] / sum[3]).toInt() shl 16) or ((sum[1] / sum[3]).toInt() shl 8) or (sum[2] / sum[3]).toInt()
}

/** [colour] at a strength that keeps the app's text readable on it: deep on a dark [page], pale on a light one. */
internal fun behindText(colour: Int, page: Int): Int {
    val hsv = ThemeStore.hsv(colour)
    val grey = hsv[1] < 0.12f
    val dark = Color(page).luminance() < 0.4f
    if (!dark) {
        return android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], if (grey) hsv[1] else hsv[1].coerceIn(0.2f, 0.36f), if (grey) 0.86f else 0.95f))
    }
    val deep = android.graphics.Color.HSVToColor(
        floatArrayOf(hsv[0], if (grey) hsv[1] else hsv[1].coerceIn(0.5f, 0.82f), if (grey) hsv[2].coerceIn(0.2f, 0.36f) else 0.52f),
    )
    // Yellow and green look lighter than the other hues at the same strength.
    return songCard(Color(deep), Color(page)).toArgb()
}

private const val HUES = 24
private const val NEUTRAL = 0xFF3A3A3C.toInt()

/** Loads the picture at [url] at about [px] pixels, or returns null while it loads or when it fails. */
@Composable
internal fun rememberPicture(url: String?, px: Int): Bitmap? {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) { loadPicture(context, url, px) }
    }
    return bitmap
}

private fun loadPicture(context: Context, url: String, px: Int): Bitmap? = runCatching {
    Glide.with(context.applicationContext)
        .asBitmap()
        .load(PlaybackArtwork.model(url))
        .submit(px, px)
        .get(12, TimeUnit.SECONDS)
}.getOrNull()
