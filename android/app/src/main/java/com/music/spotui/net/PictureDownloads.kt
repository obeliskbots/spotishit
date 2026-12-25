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

package com.music.spotui.net

import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.HttpException
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Request

/**
 * Downloads the image loader's pictures with [SharedHttp].
 *
 * Glide checks its memory and disk caches before it downloads an image; only the download step is
 * replaced. A server that speaks HTTP/2 sends all its pictures over one connection, and a download
 * that is no longer wanted ends without closing it. Glide's own loader speaks HTTP/1.1 and opened a
 * connection for nearly every cover of a list. While [SharedHttp.internetAllowed] is false, a
 * picture from an internet address fails at once.
 */
class PictureDownloads : ModelLoaderFactory<GlideUrl, InputStream>, ModelLoader<GlideUrl, InputStream> {
    /** Has the timeouts of Glide's own loader. */
    private val client by lazy {
        SharedHttp.base.newBuilder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> = this

    override fun teardown() = Unit

    override fun handles(model: GlideUrl): Boolean = true

    override fun buildLoadData(model: GlideUrl, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream> =
        ModelLoader.LoadData(model, Download(model))

    private inner class Download(private val picture: GlideUrl) : DataFetcher<InputStream> {
        @Volatile
        private var call: Call? = null

        @Volatile
        private var cancelled = false
        private var stream: InputStream? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            val opened = try {
                open()
            } catch (error: IOException) {
                return callback.onLoadFailed(error)
            } catch (error: IllegalArgumentException) {
                return callback.onLoadFailed(error)
            }
            callback.onDataReady(opened)
        }

        private fun open(): InputStream {
            val request = Request.Builder().url(picture.toStringUrl())
            picture.headers.forEach { (name, value) -> request.header(name, value) }
            val call = client.newCall(request.build()).also { call = it }
            if (cancelled) call.cancel()
            val answer = call.execute()
            if (!answer.isSuccessful) {
                answer.close()
                throw HttpException(answer.message, answer.code)
            }
            return answer.body.byteStream().also { stream = it }
        }

        override fun cleanup() {
            runCatching { stream?.close() }
        }

        override fun cancel() {
            cancelled = true
            call?.cancel()
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE
    }

    private companion object {
        const val TIMEOUT_MS = 2_500L
    }
}
