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

package com.music.spotui.playlistedit.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Loads the pictures the cover editor works with: photos chosen by the listener, the playlist's
 * artwork, and the colours taken from that artwork for the Background tool.
 */
internal object CoverArt {
    private const val TAG = "SpotishitCoverArt"

    /** The longest side a placed picture is kept at, in pixels. */
    const val MAX_SIDE = 1400

    /**
     * Decodes the photo at [uri], turned upright from its camera orientation and reduced so its
     * longer side is near [MAX_SIDE]. Returns null when it cannot be read.
     */
    suspend fun photo(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val options = BitmapFactory.Options().apply {
                inSampleSize = CoverMath.sampleFor(bounds.outWidth, bounds.outHeight, MAX_SIDE)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@runCatching null
            val upright = PhotoOrientation.upright(resolver, uri)
            if (upright.isIdentity) {
                decoded
            } else {
                val turned = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, upright, true)
                if (turned !== decoded) decoded.recycle()
                turned
            }
        }.onFailure { Log.w(TAG, "photo decode failed: ${it.message}") }.getOrNull()
    }

    /**
     * Downloads the artwork at [url] as a software bitmap no larger than [maxSide], or null. The
     * bitmap is a private copy, so it stays valid after the image loader reuses its own.
     */
    suspend fun remote(context: Context, url: String, maxSide: Int = 900): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        runCatching {
            val target = Glide.with(context.applicationContext)
                .asBitmap()
                .load(url)
                .disallowHardwareConfig()
                .submit(maxSide, maxSide)
            try {
                target.get(15, TimeUnit.SECONDS).copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                Glide.with(context.applicationContext).clear(target)
            }
        }.onFailure { Log.w(TAG, "artwork load failed: ${it.message}") }.getOrNull()
    }

    /**
     * Colours taken from the artwork at [urls] (the playlist's cover first, then its songs'), with
     * near repeats removed. Artwork that fails to load is skipped.
     */
    suspend fun colors(context: Context, urls: List<String>): List<Int> = withContext(Dispatchers.IO) {
        val found = ArrayList<Int>()
        for (url in urls.filter { it.isNotBlank() }.distinct().take(5)) {
            val bitmap = remote(context, url, maxSide = 160) ?: continue
            val palette = runCatching { Palette.from(bitmap).maximumColorCount(16).generate() }.getOrNull()
            bitmap.recycle()
            if (palette == null) continue
            listOfNotNull(
                palette.vibrantSwatch,
                palette.dominantSwatch,
                palette.darkVibrantSwatch,
                palette.mutedSwatch,
                palette.lightVibrantSwatch,
                palette.darkMutedSwatch,
            ).mapTo(found) { it.rgb }
        }
        CoverColor.distinct(found, minDistance = 30.0, limit = 8)
    }
}
