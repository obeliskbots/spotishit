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

@file:OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.tv

import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.music.spotui.stream.Lang

/**
 * Artwork helpers for the TV interface.
 *
 * Every image on a TV screen is decoded at the size it is drawn at, so a 64 dp row thumbnail
 * never holds a 640 pixel bitmap in memory. Spotify image addresses carry their size in the
 * file name; [sized] picks the smallest published size that still covers the requested pixels.
 */
object TvImages {

    private val albumSizes = listOf(64 to "ab67616d00004851", 300 to "ab67616d00001e02", 640 to "ab67616d0000b273")
    private val artistSizes = listOf(160 to "ab6761610000f178", 320 to "ab67616100005174", 640 to "ab6761610000e5eb")

    /** Returns [url] rewritten to the smallest published Spotify size of at least [px] pixels. */
    fun sized(url: String, px: Int): String {
        if (url.isBlank()) return url
        if (url.contains("i.scdn.co/image/") || url.contains("image-cdn") && url.contains("spotifycdn.com/image/")) {
            val id = url.substringAfterLast('/')
            rewrite(id, albumSizes, px)?.let { return url.substringBeforeLast('/') + "/" + it }
            rewrite(id, artistSizes, px)?.let { return url.substringBeforeLast('/') + "/" + it }
            return url
        }
        if (url.contains("mosaic.scdn.co/")) {
            val size = when {
                px <= 60 -> "60"
                px <= 300 -> "300"
                else -> "640"
            }
            return url.replace(Regex("mosaic\\.scdn\\.co/(60|300|640)/"), "mosaic.scdn.co/$size/")
        }
        return url
    }

    /** Decodes a picture at [px] pixels, on low-end devices in RGB_565, which halves its memory. */
    fun decodedAt(request: RequestBuilder<Drawable>, px: Int): RequestBuilder<Drawable> {
        val sized = request.override(px, px).diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
        return if (TvPerf.lowEnd) sized.format(DecodeFormat.PREFER_RGB_565) else sized
    }

    private fun rewrite(id: String, table: List<Pair<Int, String>>, px: Int): String? {
        val current = table.firstOrNull { id.startsWith(it.second) } ?: return null
        val wanted = table.firstOrNull { it.first >= px } ?: table.last()
        return wanted.second + id.removePrefix(current.second)
    }
}

/**
 * Artwork image decoded at its drawn size.
 *
 * [size] is the larger drawn edge; the bitmap is requested at that many pixels and, on low-end
 * devices, in RGB_565 to halve its memory. A flat surface colour stands in while it loads.
 */
@Composable
fun TvImage(
    model: String,
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    placeholderColor: Color = TvColors.surfaceRaised(),
    alpha: Float = 1f,
) {
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(32)
    val sizedModel = remember(model, px) { TvImages.sized(model, px) }
    val painter = remember(placeholderColor) { ColorPainter(placeholderColor) }
    // The name belongs to the place of the picture: a card whose picture is missing keeps it.
    val named = if (contentDescription == null) Modifier else Modifier.semantics {
        this.contentDescription = Lang.name(contentDescription)
        role = Role.Image
    }
    Box(modifier = modifier.then(named).clip(shape).background(placeholderColor)) {
        if (sizedModel.isNotBlank()) {
            GlideImage(
                model = sizedModel,
                contentDescription = null,
                contentScale = contentScale,
                alignment = alignment,
                alpha = alpha,
                loading = placeholder(painter),
                failure = placeholder(painter),
                modifier = Modifier.matchParentSize(),
                requestBuilderTransform = { TvImages.decodedAt(it, px) },
            )
        }
    }
}
