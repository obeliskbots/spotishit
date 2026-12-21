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

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.model.stream.HttpGlideUrlLoader
import java.io.IOException
import java.io.InputStream

/**
 * Keeps the image loader off the internet while Offline mode is on.
 *
 * Glide checks its memory and disk caches before it downloads an image, so pictures that were
 * shown before still appear. Only the download step is replaced: while [DataMode.offlineNow] is
 * true a picture from an internet address fails at once instead of being requested; addresses
 * on this phone or the local network, and every request outside Offline mode, go to Glide's
 * own HTTP loader as before.
 */
object OfflineGlide {
    @Volatile
    private var installed = false

    /** Replaces Glide's URL loader once per process. Call off the main thread. */
    @JvmStatic
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            runCatching {
                Glide.get(context.applicationContext).registry
                    .replace(GlideUrl::class.java, InputStream::class.java, Factory())
            }
            installed = true
        }
    }

    private class Factory : ModelLoaderFactory<GlideUrl, InputStream> {
        private val http = HttpGlideUrlLoader.Factory()

        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> =
            Loader(http.build(multiFactory))

        override fun teardown() = http.teardown()
    }

    private class Loader(private val http: ModelLoader<GlideUrl, InputStream>) : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(model: GlideUrl, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream>? {
            val host = runCatching { model.toURL().host }.getOrNull().orEmpty()
            if (DataMode.offlineNow() && !SharedHttp.localHost(host)) return ModelLoader.LoadData(model, Refused)
            return http.buildLoadData(model, width, height, options)
        }

        override fun handles(model: GlideUrl): Boolean = http.handles(model)
    }

    /** A download that fails at once because Offline mode is on. */
    private object Refused : DataFetcher<InputStream> {
        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            callback.onLoadFailed(IOException("Offline mode is on"))
        }

        override fun cleanup() = Unit

        override fun cancel() = Unit

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE
    }
}
