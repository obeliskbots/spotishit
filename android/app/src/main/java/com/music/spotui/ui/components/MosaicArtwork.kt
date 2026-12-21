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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import com.music.spotui.playlistedit.PlaylistEditLogic
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Draws the four-picture playlist covers the app makes itself
 * ([PlaylistEditLogic.MOSAIC_PREFIX] addresses): the four album pictures fill a square two by two,
 * in the order the address lists them. Once [install] has run, every image view that loads a
 * picture address through the image library can show such a cover; the drawn cover is kept in
 * the library's disk cache like any downloaded picture.
 *
 * Each quarter is read from the image library's disk cache when it holds the picture, else
 * downloaded once over HTTPS. The quarters are read here rather than through nested image library
 * requests, which would wait on the same worker threads that run this one.
 */
object MosaicArtwork {
    private const val TAG = "SpotishitMosaic"

    /** Side of one quarter of a drawn cover, in pixels; the cover is twice as wide. */
    private const val TILE = 320

    /** Connect and read timeout for a quarter's download, in milliseconds. */
    private const val TIMEOUT_MS = 8_000

    @Volatile
    private var installed = false

    /** Adds the loader for drawn covers to the image library once per process. */
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = context.applicationContext
            runCatching {
                Glide.get(app).registry.prepend(String::class.java, InputStream::class.java, Factory(app))
                installed = true
            }.onFailure { Log.w(TAG, "installing the cover loader failed: ${it.message}") }
        }
    }

    private class Factory(private val app: Context) : ModelLoaderFactory<String, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<String, InputStream> = Loader(app)
        override fun teardown() = Unit
    }

    private class Loader(private val app: Context) : ModelLoader<String, InputStream> {
        override fun buildLoadData(model: String, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream> =
            ModelLoader.LoadData(ObjectKey(model), Fetcher(app, model))

        override fun handles(model: String): Boolean = model.startsWith(PlaylistEditLogic.MOSAIC_PREFIX)
    }

    private class Fetcher(private val app: Context, private val model: String) : DataFetcher<InputStream> {
        @Volatile
        private var cancelled = false
        private var stream: InputStream? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            try {
                val parts = PlaylistEditLogic.mosaicParts(model).orEmpty().take(4)
                if (parts.size < 4) throw IOException("a drawn cover needs four pictures")
                val cover = Bitmap.createBitmap(TILE * 2, TILE * 2, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(cover)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                parts.forEachIndexed { index, url ->
                    if (cancelled) throw IOException("cancelled")
                    val tile = decode(read(url)) ?: throw IOException("picture ${index + 1} could not be read")
                    val left = (index % 2) * TILE
                    val top = (index / 2) * TILE
                    canvas.drawBitmap(tile, null, Rect(left, top, left + TILE, top + TILE), paint)
                    tile.recycle()
                }
                val out = ByteArrayOutputStream()
                cover.compress(Bitmap.CompressFormat.JPEG, 90, out)
                cover.recycle()
                stream = ByteArrayInputStream(out.toByteArray()).also { callback.onDataReady(it) }
            } catch (error: Exception) {
                callback.onLoadFailed(error)
            }
        }

        /** The bytes of the picture at [url]: from the image library's disk cache, else downloaded. */
        private fun read(url: String): ByteArray {
            com.music.spotui.stream.PlaybackArtwork.cachedSource(app, url)?.let { return it }
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                if (connection.responseCode !in 200..299) throw IOException("picture answered ${connection.responseCode}")
                return connection.inputStream.use { it.readBytes() }
            } finally {
                connection.disconnect()
            }
        }

        /** [bytes] decoded at about the size of one quarter. */
        private fun decode(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TILE) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }

        override fun cleanup() {
            runCatching { stream?.close() }
        }

        override fun cancel() {
            cancelled = true
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE
    }
}
