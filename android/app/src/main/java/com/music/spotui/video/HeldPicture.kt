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
package com.music.spotui.video

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Frames of the app until a video frame the player reported is certainly on screen. */
private const val FRAMES_TO_SCREEN = 3

/**
 * Reads the last frame shown by a video surface, scaled to the given size, or returns null when
 * there is none. Called on the main thread, where the surface is taken; the bitmap is allocated
 * and the copy requested on a worker, because before Android 14 the request performs the copy on
 * the calling thread. The surface belongs to the view's holder and is not released here.
 */
internal suspend fun readPicture(view: SurfaceView, width: Int, height: Int): Bitmap? {
    val source = view.holder.surface
    if (source == null || !source.isValid || width <= 0 || height <= 0) return null
    return withContext(Dispatchers.Default) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        suspendCancellableCoroutine { done ->
            done.invokeOnCancellation { if (!bitmap.isRecycled) bitmap.recycle() }
            PixelCopy.request(source, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    if (done.isActive) done.resume(bitmap) else if (!bitmap.isRecycled) bitmap.recycle()
                } else {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    if (done.isActive) done.resume(null)
                }
            }, Handler(Looper.getMainLooper()))
        }
    }
}

/** The picture on [view] at half size, or null when it cannot be read. */
private suspend fun halfSizePicture(view: SurfaceView): ImageBitmap? = try {
    readPicture(view, view.width / 2, view.height / 2)?.asImageBitmap()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/**
 * The picture to draw over the video on [view] while its surface is empty, or null when the
 * surface shows the video itself.
 *
 * The system takes the surface of a [SurfaceView] away while the app is hidden and gives it an
 * empty one on return, on which the player draws only a moment later. A copy made as the app is
 * left covers that moment, so the video is there at once. [shown] tells whether the player has
 * drawn on the present surface. A copy is dropped when [video], which names what the view shows,
 * changes.
 */
@Composable
internal fun rememberHeldPicture(
    view: SurfaceView?,
    shown: Boolean,
    video: Any?,
    read: suspend (SurfaceView) -> ImageBitmap? = ::halfSizePicture,
): ImageBitmap? {
    var held by remember(video) { mutableStateOf<ImageBitmap?>(null) }
    var settled by remember(video) { mutableStateOf(false) }
    val showsVideo by rememberUpdatedState(shown)
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, view, video) {
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_PAUSE || view == null) return@LifecycleEventObserver
            // While the surface is still empty, the copy that stands in for it stays.
            if (showsVideo) {
                held = null
                scope.launch { held = read(view) }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(shown, video) {
        settled = false
        if (shown) {
            repeat(FRAMES_TO_SCREEN) { withFrameMillis {} }
            settled = true
        }
    }
    return held.takeUnless { shown && settled }
}
