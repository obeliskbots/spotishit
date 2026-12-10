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

package com.music.spotui.di

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.Color
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.music.spotui.lyrics.SpicyArt
import com.music.spotui.lyrics.SpicyPalette

/**
 * Colour extraction for cover art.
 *
 * Both single-colour helpers download the image with Glide, store it for the lyrics
 * artwork cache ([SpicyArt]) and animate towards the colour that [SpicyPalette] derives
 * from the bitmap. [extractCoverPalette] instead builds a [CoverPaletteColors] set from
 * a 64 x 64 copy of the image using the androidx.palette swatches.
 */
class Palette {

    /**
     * Loads [imageUrl] and reports its dominant colour to [onColorExtracted], animating from
     * the previous value for the same callback.
     */
    fun extractFirstColorFromImageUrl(
        context: Context,
        imageUrl: String,
        onColorExtracted: (Color) -> Unit,
    ) {
        loadArtwork(context, imageUrl, onColorExtracted)
    }

    /**
     * Loads [imageUrl] and reports the colour that [extractFirstColorFromImageUrl] would report
     * for the same image. Both helpers use the same loading path.
     */
    fun extractSecondColorFromCoverUrl(
        context: Context,
        imageUrl: String,
        onColorExtracted: (Color) -> Unit,
    ) {
        loadArtwork(context, imageUrl, onColorExtracted)
    }

    /**
     * Loads [imageUrl], scales it to 64 x 64 and reports the primary, secondary and accent
     * colours to [onPaletteExtracted]. Nothing is reported when no dominant swatch exists.
     */
    fun extractCoverPalette(
        context: Context,
        imageUrl: String,
        onPaletteExtracted: (CoverPaletteColors) -> Unit,
    ) {
        if (imageUrl.isBlank()) return
        Glide.with(context)
            .asBitmap()
            .load(com.music.spotui.stream.PlaybackArtwork.model(imageUrl, null))
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    val scaled = Bitmap.createScaledBitmap(resource, 64, 64, true)
                    androidx.palette.graphics.Palette.from(scaled).generate { palette ->
                        if (palette == null) return@generate
                        val dominant = palette.dominantSwatch?.rgb ?: return@generate
                        val primary = (palette.vibrantSwatch ?: palette.darkVibrantSwatch)?.rgb ?: dominant
                        val secondary = (palette.mutedSwatch ?: palette.lightMutedSwatch ?: palette.darkMutedSwatch)?.rgb
                            ?: dominant
                        val accent = (palette.lightVibrantSwatch ?: palette.darkVibrantSwatch ?: palette.vibrantSwatch)
                            ?.rgb ?: dominant
                        onPaletteExtracted(
                            CoverPaletteColors(
                                primary = opaque(primary),
                                secondary = opaque(secondary),
                                accent = opaque(accent),
                            ),
                        )
                    }
                }

                override fun onLoadCleared(placeholder: Drawable?) {
                    // No state is held between loads, so there is nothing to release.
                }
            })
    }

    private fun loadArtwork(context: Context, imageUrl: String, onColorExtracted: (Color) -> Unit) {
        if (imageUrl.isBlank()) return
        Glide.with(context)
            .asBitmap()
            .load(com.music.spotui.stream.PlaybackArtwork.model(imageUrl, null))
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    SpicyArt.offer(imageUrl, resource)
                    SpicyPalette.animate(onColorExtracted, SpicyPalette.fromBitmap(resource))
                }

                override fun onLoadCleared(placeholder: Drawable?) {
                    // No state is held between loads, so there is nothing to release.
                }
            })
    }

    /** Converts a 24-bit RGB value from a swatch to an opaque Compose colour. */
    private fun opaque(rgb: Int): Color = Color(rgb or (0xFF shl 24))
}
