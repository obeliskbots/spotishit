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

package com.music.spotui.ui.notification

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.bumptech.glide.RequestManager
import com.music.spotui.lyrics.SpicyArt
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads the cover of a track for the media session, the lock screen and the home screen
 * widgets. Copies already on the device are used first: the pinned artwork store, the image
 * cache entries of the same album image in any size, and the lyrics screen's cover. Only when
 * none exists is the image downloaded, with a socket timeout long enough for slow mobile
 * networks.
 */
object SessionCover {
    private const val TAG = "SessionCover"

    /** Socket timeout for a cover download. */
    private const val SOCKET_TIMEOUT_MS = 15_000

    /** Longest wait for a cover that is read from a cache. */
    private const val CACHE_WAIT_S = 3L

    /** Longest wait for a cover that is downloaded. */
    private const val NETWORK_WAIT_S = 20L

    /**
     * The cover at [uri] as a bitmap no larger than [px] on its longest edge, or null when no
     * copy exists and [allowNetwork] is false, the connection is not usable or the download
     * failed. Blocks, so it runs on a worker thread.
     */
    fun load(context: Context, manager: RequestManager, uri: String, px: Int, allowNetwork: Boolean = true): Bitmap? {
        // A paused request manager holds every load below until it is resumed, which used to
        // happen only when the app was opened. The cover is shown on the lock screen while the
        // app is closed, so a paused manager is resumed first.
        if (manager.isPaused) {
            Log.i(TAG, "image requests were paused; resuming them for the session cover")
            manager.resumeRequests()
        }
        PlaybackArtwork.existingArtwork(uri)?.let { file ->
            decode(manager, file, cacheOnly = false, px)?.let { return it }
        }
        if (PhoneCovers.isOne(uri)) {
            return PhoneCovers.read(context, uri)?.let { decode(manager, it, cacheOnly = false, px) }
        }
        for (candidate in NowArtwork.cacheUrls(uri)) {
            val source = PlaybackArtwork.cachedSource(context, candidate)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val cached = source ?: SpicyArt.cachedCover(context, candidate)
            if (cached != null) {
                decode(manager, cached, cacheOnly = false, px)?.let { return it }
            }
            decode(manager, candidate, cacheOnly = true, px)?.let { return it }
        }
        if (!allowNetwork || NetworkNotice.isUnvalidatedOrOffline(context)) return null
        return decode(manager, uri, cacheOnly = false, px)
    }

    /**
     * Decodes [model] (a file, encoded image bytes, or an image address that the image loader
     * fetches into its disk cache) into one software bitmap no larger than [px] on its longest
     * edge. Images are never enlarged. The image loader only supplies the encoded file: decoding
     * through it as well left each decoded cover in its bitmap pool after the copy handed to the
     * caller, which kept an unused 2 MB bitmap per cover in memory.
     */
    private fun decode(manager: RequestManager, model: Any, cacheOnly: Boolean, px: Int): Bitmap? {
        if (model is ByteArray) return decodeBounded(px) { options -> BitmapFactory.decodeByteArray(model, 0, model.size, options) }
        if (model is File) return decodeBounded(px) { options -> BitmapFactory.decodeFile(model.path, options) }
        // The download-only request keeps the encoded image in the disk cache, as the app's own
        // screens do; its default low priority is raised so the cover does not wait behind them.
        val target = manager.downloadOnly()
            .load(model)
            .priority(com.bumptech.glide.Priority.NORMAL)
            .onlyRetrieveFromCache(cacheOnly)
            .timeout(SOCKET_TIMEOUT_MS)
            .submit()
        return try {
            val file = target.get(if (cacheOnly) CACHE_WAIT_S else NETWORK_WAIT_S, TimeUnit.SECONDS)
            decodeBounded(px) { options -> BitmapFactory.decodeFile(file.path, options) }
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { manager.clear(target) }
        }
    }

    /**
     * Runs [decoder] once for the image size and once for the pixels, sampling the image down by
     * a power of two while it stays at least [px] on its longest edge, then scaling the remainder
     * down to [px] when needed.
     */
    private fun decodeBounded(px: Int, decoder: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decoder(bounds)
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= px) sample *= 2
        val decoded = decoder(BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val decodedLongest = max(decoded.width, decoded.height)
        if (decodedLongest <= px) return decoded
        val scale = px.toFloat() / decodedLongest
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).roundToInt().coerceAtLeast(1),
            (decoded.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }
}
