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
import android.net.Uri
import android.os.Build
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceBitmapLoader
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException

/**
 * Loads artwork for the media session (notification, lock screen, connected cars).
 *
 * Offline-pinned artwork is read first. Network images then come from the image loader's disk
 * cache, which the app's own screens fill, so artwork that is shown in the app is also shown on
 * the lock screen without a network connection. Only an image that is not cached is
 * downloaded, through the same loader so that it is cached for the next time. The covers of the
 * phone's own songs come from [PhoneCovers]. Media3's DataSourceBitmapLoader remains the fallback
 * and handles every other scheme.
 */
internal class SessionBitmapLoader(
    private val context: Context,
    private val executor: ListeningExecutorService,
    private val delegate: DataSourceBitmapLoader,
    /** The artwork address whose loaded cover has exactly these bytes, if any. */
    private val coverKeyOf: (ByteArray) -> String?,
) : BitmapLoader {
    /**
     * The session asks for the current cover twice: by its address while no cover is attached
     * to the metadata, and by the attached bytes afterwards. Both describe the same image, so
     * the last decoded cover is kept with its address and handed out for either request, and
     * one decoded copy stays in memory instead of two.
     */
    private var lastKey: String? = null
    private var lastCover: ListenableFuture<Bitmap>? = null

    @Synchronized
    private fun shared(key: String?, load: () -> ListenableFuture<Bitmap>): ListenableFuture<Bitmap> {
        val last = lastCover
        if (key != null && key == lastKey && last != null && (!last.isDone || loaded(last))) return last
        val future = Futures.transform(load(), ::inSharedMemory, MoreExecutors.directExecutor())
        if (key != null) {
            lastKey = key
            lastCover = future
        }
        return future
    }

    /**
     * The session's own size-limiting loader moves every cover into shared memory before it is
     * sent to the system, copying any bitmap that is not there yet. Handing it a cover that
     * already lives in shared memory lets it keep that object, so the copy made here replaces
     * the decoded bitmap instead of existing next to it.
     */
    private fun inSharedMemory(bitmap: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return bitmap
        val shared = bitmap.asShared()
        if (shared !== bitmap) bitmap.recycle()
        return shared
    }

    private fun loaded(future: ListenableFuture<Bitmap>): Boolean =
        !future.isCancelled && runCatching { future.get() }.getOrNull()?.isRecycled == false

    override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        shared(coverKeyOf(data)) { delegate.decodeBitmap(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val normalized = normalizeSessionArtworkUri(uri.toString()) ?: uri
        val scheme = normalized.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && !PhoneCovers.isOne(normalized.toString())) {
            return Futures.transform(delegate.loadBitmap(normalized), ::inSharedMemory, MoreExecutors.directExecutor())
        }
        return shared(normalized.toString()) {
            executor.submit<Bitmap> {
                val manager = Glide.with(context)
                loadSessionCover(context, manager, normalized.toString())
                    ?: throw IOException("Artwork unavailable")
            }
        }
    }
}

/** Largest edge of the cover attached to the session metadata. */
private const val EMBEDDED_COVER_PX = 720

/** The cover at [uri] in the size that the session shows (see [SessionCover.load]). Blocks. */
internal fun loadSessionCover(
    context: Context,
    manager: RequestManager,
    uri: String,
    allowNetwork: Boolean = true,
): Bitmap? = SessionCover.load(context, manager, uri, EMBEDDED_COVER_PX, allowNetwork)
