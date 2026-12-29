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

package com.music.spotui.ui.nowplaying

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.os.Build
import android.util.Log
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.navigation.NavController
import com.music.spotui.play.SearchOverlay
import com.music.spotui.ui.screens.PageBelow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.vibes.CustomizeMode
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The page Now Playing was opened from, seen while Now Playing rises over it, is pulled down or
 * leaves on a phone.
 *
 * Only the page on top of the navigation graph exists, so a moving Now Playing would uncover an
 * empty background. The page is therefore taken as a picture when Now Playing opens. Once Now
 * Playing is in its place the picture is kept compressed, in a few hundred kilobytes, and unpacked
 * while a finger is on Now Playing.
 *
 * When Now Playing has left, the page itself takes the place of its picture. The two differ a
 * little: the picture was compressed, and the page is built anew. The picture therefore fades out
 * over the page.
 */
internal object PageBehind {
    private const val TAG = "PageBehind"
    private const val QUALITY = 90

    private class Taken(val entry: String, val file: ByteArray)

    private val scope: CoroutineScope = MainScope()

    /** What the navigation graph drew last. */
    var drawn: GraphicsLayer? = null
    private var taken: Taken? = null
    private var packing: Job? = null
    private var unpacking: Job? = null

    /** The picture while a finger is on Now Playing or the page moves, or null. */
    private var picture by mutableStateOf<ImageBitmap?>(null)

    /** The picture that fades out over the page it shows, or null. */
    var parting by mutableStateOf<ImageBitmap?>(null)

    /** Takes the page [nav] is on, just before Now Playing opens over it. */
    fun take(nav: NavController) {
        packing?.cancel()
        taken = null
        parting = null
        rest()
        val entry = nav.currentBackStackEntry?.id ?: return
        val layer = drawn?.takeIf { it.size.width > 0 && it.size.height > 0 } ?: return
        // A search lies over the pages in a view of its own, which the picture would not show.
        if (SearchOverlay.isOpen()) return
        val background = AppBackground.toArgb()
        // The page is drawn into the picture before this returns, because its next frame is Now Playing's.
        packing = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val page = runCatching { layer.toImageBitmap().asAndroidBitmap() }
                .onFailure { Log.w(TAG, "not taken: ${it.message}") }
                .getOrNull() ?: return@launch
            val shown = page.asImageBitmap()
            scope.freeAfterUse(page) { picture === shown || parting === shown }
            if (!CustomizeMode.open) picture = shown
            try {
                taken = Taken(entry, withContext(Dispatchers.Default) { packed(page, background) })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (picture === shown) picture = null
                throw cancelled
            }
        }
    }

    /** The page below Now Playing on [nav], for as long as Now Playing is open there. */
    fun of(nav: NavController): PageBelow = object : PageBelow {
        override val picture get() = PageBehind.picture
        override val seen get() = picture != null || unpacking?.isActive == true
        override fun touched() = unpack(nav)
        override suspend fun ready() {
            unpacking?.join()
        }
        override fun rest() = PageBehind.rest()
        override fun uncovered() {
            parting = PageBehind.picture
        }
    }

    /** Unpacks the picture when it is of the page that is below Now Playing on [nav]. */
    private fun unpack(nav: NavController) {
        val kept = taken?.takeIf { it.entry == nav.previousBackStackEntry?.id } ?: return
        if (picture != null || unpacking?.isActive == true) return
        unpacking = scope.launch {
            // The finger may be gone before the picture is there, which nobody needs then.
            val page = withContext(NonCancellable + Dispatchers.Default) {
                BitmapFactory.decodeByteArray(kept.file, 0, kept.file.size, forDrawing)
            } ?: return@launch
            if (!isActive) return@launch page.recycle()
            val shown = page.asImageBitmap()
            picture = shown
            scope.freeAfterUse(page) { picture === shown || parting === shown }
        }
    }

    /** Pixels that only the graphics hold, without a second copy in the memory of the app. */
    private val forDrawing get() = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE }

    /** Gives back the memory of the unpacked picture. The next touch unpacks it again. */
    private fun rest() {
        unpacking?.cancel()
        picture = null
    }

    private fun packed(page: Bitmap, background: Int): ByteArray {
        val whole = page.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(whole).drawColor(background, PorterDuff.Mode.DST_OVER)
        return ByteArrayOutputStream().also {
            whole.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)
            whole.recycle()
        }.toByteArray()
    }
}

/**
 * Frees [picture] as soon as it is no longer [used], which has to be read from Compose state. A picture of a
 * whole window takes about 10 MB, and Java would keep it until it collects garbage the next time.
 */
internal fun CoroutineScope.freeAfterUse(picture: Bitmap, used: () -> Boolean) = launch {
    snapshotFlow(used).first { !it }
    // The frame that is drawn now may have begun with the picture.
    delay(DRAWN_MS)
    picture.recycle()
}

/** Longer than a frame takes, in milliseconds. */
private const val DRAWN_MS = 100L

/** Records what is drawn here, so that [PageBehind] can take a picture of it. */
@Composable
internal fun Modifier.recordedForPageBehind(): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return this
    val layer = rememberGraphicsLayer()
    val parting = PageBehind.parting
    val shown = remember(parting) { mutableFloatStateOf(1f) }
    LaunchedEffect(parting) {
        if (parting == null) return@LaunchedEffect
        // The page is built in the first of these frames and drawn by the second.
        repeat(2) { withFrameNanos {} }
        animate(1f, 0f, animationSpec = tween(PARTING_MS, easing = LinearEasing)) { value, _ -> shown.floatValue = value }
        PageBehind.parting = null
    }
    DisposableEffect(layer) {
        PageBehind.drawn = layer
        onDispose { if (PageBehind.drawn === layer) PageBehind.drawn = null }
    }
    return drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
        val over = parting ?: return@drawWithContent
        if (over.width == size.width.roundToInt() && over.height == size.height.roundToInt()) drawImage(over, alpha = shown.floatValue)
    }
}

/** How long the picture of a page fades over the page. */
private const val PARTING_MS = 120
