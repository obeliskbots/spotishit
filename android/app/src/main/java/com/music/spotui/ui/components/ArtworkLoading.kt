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

import android.graphics.drawable.Drawable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.stream.PlaybackOfflineSignal
import com.music.spotui.R
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val ARTWORK_LOADING_DELAY_MS = 500L

/**
 * Remembers which artwork addresses have been shown before, across app restarts.
 *
 * Glide keeps those images in its disk cache, so they appear within a few frames. For them no
 * loading placeholder is drawn while the image is read back from disk: a screen the listener has
 * seen before, such as Home, then appears with its covers instead of a row of loading cards. Only
 * a hash of each address is kept, in a bounded file in the app's private storage.
 */
internal object ArtworkSeen {
    private const val FILE = "artwork-seen.txt"
    private const val MAX_ENTRIES = 6_000

    private val hashes: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    private val order = java.util.concurrent.ConcurrentLinkedQueue<Int>()

    @Volatile
    private var file: java.io.File? = null

    @Volatile
    private var saveScheduled = false

    private val writer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "spotishit-artwork-seen").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private fun load(context: android.content.Context) {
        if (file != null) return
        synchronized(this) {
            if (file != null) return
            val target = java.io.File(context.applicationContext.noBackupFilesDir, FILE)
            runCatching {
                if (target.isFile) {
                    target.forEachLine { line -> line.toIntOrNull()?.let { if (hashes.add(it)) order.add(it) } }
                }
            }
            file = target
        }
    }

    fun contains(context: android.content.Context, url: String): Boolean {
        if (url.isEmpty()) return false
        load(context)
        return url.hashCode() in hashes
    }

    fun add(context: android.content.Context, url: String) {
        if (url.isEmpty()) return
        load(context)
        val hash = url.hashCode()
        if (!hashes.add(hash)) return
        order.add(hash)
        while (hashes.size > MAX_ENTRIES) order.poll()?.let { hashes.remove(it) } ?: break
        if (saveScheduled) return
        saveScheduled = true
        writer.schedule({
            saveScheduled = false
            val target = file ?: return@schedule
            runCatching {
                val temp = java.io.File(target.path + ".tmp")
                temp.bufferedWriter().use { out -> order.forEach { out.write(it.toString()); out.newLine() } }
                temp.renameTo(target)
            }
        }, 5, java.util.concurrent.TimeUnit.SECONDS)
    }
}

/**
 * Animated loading surface for track and playlist artwork.
 *
 * Displays a sleek dark gradient card with a diagonal glossy shimmer sweep and, for full-size
 * artwork (such as Now Playing), a soft breathing ring with animated audio-wave bars.
 */
@Composable
fun ArtworkLoadingPlaceholder(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val transition = rememberInfiniteTransition(label = "artwork-loading")
    val shimmer by transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (compact) 1500 else 1700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer",
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    val wavePhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wave",
    )

    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                colors = listOf(Color(0xFF1A1C24), Color(0xFF121319)),
            ),
        ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val minDim = min(w, h)
            val center = Offset(w / 2f, h / 2f)

            // Diagonal shimmer highlight sweeping across the card.
            val band = minDim * 0.55f
            val startX = (w + band) * shimmer - band
            val startY = (h + band) * shimmer - band
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = if (compact) 0.08f else 0.07f),
                        Color.White.copy(alpha = if (compact) 0.14f else 0.12f),
                        Color.White.copy(alpha = if (compact) 0.08f else 0.07f),
                        Color.Transparent,
                    ),
                    start = Offset(startX, startY),
                    end = Offset(startX + band, startY + band),
                ),
            )

            if (compact) {
                // Compact tile/mini-player emblem: soft pulsing ring and three miniature bars.
                val ringRadius = minDim * (0.27f + 0.03f * pulse)
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f + 0.08f * pulse),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = (minDim * 0.045f).coerceAtLeast(1.5f)),
                )
                val barCount = 3
                val barW = (minDim * 0.075f).coerceAtLeast(2f)
                val gap = barW * 0.9f
                val totalW = barCount * barW + (barCount - 1) * gap
                val left = center.x - totalW / 2f
                for (i in 0 until barCount) {
                    val wave = 0.45f + 0.55f * ((sin(wavePhase + i * 1.3f) + 1f) * 0.5f)
                    val barH = minDim * 0.24f * wave
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.28f + 0.14f * wave),
                        topLeft = Offset(left + i * (barW + gap), center.y - barH / 2f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            } else {
                // Full Now Playing emblem: soft radial aura, concentric rings, and smooth wave bars.
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.09f + 0.04f * pulse),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = minDim * 0.42f,
                    ),
                    radius = minDim * 0.42f,
                    center = center,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.08f + 0.05f * pulse),
                    radius = minDim * (0.26f + 0.025f * pulse),
                    center = center,
                    style = Stroke(width = (minDim * 0.008f).coerceAtLeast(2f)),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f + 0.06f * (1f - pulse)),
                    radius = minDim * (0.18f + 0.015f * (1f - pulse)),
                    center = center,
                    style = Stroke(width = (minDim * 0.009f).coerceAtLeast(2f)),
                )
                val barCount = 5
                val barW = (minDim * 0.024f).coerceAtLeast(4f)
                val gap = barW * 1.15f
                val totalW = barCount * barW + (barCount - 1) * gap
                val left = center.x - totalW / 2f
                val envelope = floatArrayOf(0.55f, 0.85f, 1.0f, 0.85f, 0.55f)
                for (i in 0 until barCount) {
                    val wave = 0.35f + 0.65f * ((sin(wavePhase + i * 0.95f) + 1f) * 0.5f)
                    val barH = minDim * 0.16f * envelope[i] * wave
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.32f + 0.28f * wave),
                        topLeft = Offset(left + i * (barW + gap), center.y - barH / 2f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }
        }
    }
}

/**
 * Resilient Compose artwork image backed by Glide.
 *
 * - Reads locally pinned offline artwork first via [PlaybackArtwork.model].
 * - Shares cached high-quality Spotify covers between Now Playing and compact thumbnails via
 *   [NowArtwork.request] / [NowArtwork.requestThumbnail].
 * - Shows cached artwork as soon as Glide returns it and animates only a slow load.
 * - Automatically retries failed loads when connectivity returns or after a short backoff while
 *   online, so artwork never stays permanently stuck on a placeholder.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ResilientArtworkImage(
    url: String,
    modifier: Modifier = Modifier,
    highRes: Boolean = false,
    compact: Boolean = false,
    contentDescription: String = "",
) {
    val cleanUrl = url.trim()
    val context = LocalContext.current
    // Artwork shown before is on disk and appears within a few frames, so it gets no loading
    // placeholder: the space stays empty for that moment instead of flashing a loading card.
    val seenBefore = remember(cleanUrl) { ArtworkSeen.contains(context, cleanUrl) }
    val offlineVersion = PlaybackOfflineSignal.currentVersion()
    val network by NetworkNoticeStore.state.collectAsState()

    var isLoaded by remember(cleanUrl) { mutableStateOf(false) }
    var retryGen by remember(cleanUrl) { mutableIntStateOf(0) }
    val resolvedModel = remember(cleanUrl, offlineVersion) { PlaybackArtwork.model(cleanUrl, null) }
    val cacheOnly = network.offline
    val requestHighRes = highRes && (cacheOnly || network.state == NetworkState.ONLINE)
    var failed by remember(resolvedModel, retryGen, cacheOnly, requestHighRes) { mutableStateOf(false) }
    var autoRetried by remember(cleanUrl, network.connectivityGeneration) { mutableStateOf(false) }

    LaunchedEffect(failed, isLoaded, network.state, cacheOnly) {
        if (failed && !isLoaded && !autoRetried && !cacheOnly && network.state == NetworkState.ONLINE) {
            delay(2_000)
            autoRetried = true
            retryGen++
        }
    }

    var showLoading by remember(cleanUrl, retryGen, cacheOnly, failed) { mutableStateOf(false) }
    LaunchedEffect(cleanUrl, retryGen, isLoaded, cacheOnly, failed) {
        if (!isLoaded && cleanUrl.isNotEmpty() && !cacheOnly && !failed && !seenBefore) {
            delay(ARTWORK_LOADING_DELAY_MS)
            showLoading = true
        }
    }

    Box(modifier = modifier) {
        if (!isLoaded && !(seenBefore && !failed)) {
            if (showLoading) {
                ArtworkLoadingPlaceholder(modifier = Modifier.fillMaxSize(), compact = compact)
            } else {
                Image(
                    painterResource(R.drawable.placeholder),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (cleanUrl.isNotEmpty()) {
            key(resolvedModel, retryGen, cacheOnly, requestHighRes) {
                GlideImage(
                    modifier = Modifier.fillMaxSize(),
                    model = resolvedModel,
                    requestBuilderTransform = remember(resolvedModel, requestHighRes, retryGen, cacheOnly) {
                        val baseTransform = if (requestHighRes) {
                            NowArtwork.request(cleanUrl)
                        } else {
                            NowArtwork.requestThumbnail(cleanUrl)
                        }
                        @Suppress("UNCHECKED_CAST")
                        val typed = baseTransform as (RequestBuilder<Drawable>) -> RequestBuilder<Drawable>
                        val listener = object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean,
                            ): Boolean {
                                if (!isLoaded) failed = true
                                return false
                            }

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean,
                            ): Boolean {
                                isLoaded = true
                                failed = false
                                ArtworkSeen.add(context, cleanUrl)
                                return false
                            }
                        }
                        { builder: RequestBuilder<Drawable> ->
                            typed(builder.addListener(listener))
                        }
                    },
                    contentScale = ContentScale.Crop,
                    contentDescription = contentDescription,
                )
            }
        }
    }
}
