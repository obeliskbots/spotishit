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
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.music.spotui.threads.Workers
import com.music.spotui.update.NetworkBannerState
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val ARTWORK_LOADING_DELAY_MS = 500L

/**
 * Decoding rules for artwork shown through Compose image surfaces.
 *
 * The Compose image already crops to its box when it draws ([ContentScale.Crop]), so the request
 * itself carries no crop step. Without that step the image loader can decode straight into a
 * GPU-resident bitmap, which is stored once instead of as a CPU copy plus an uploaded GPU
 * texture. The image loader only does so when a request asks for it, so [apply] asks for it; it
 * still decodes into ordinary memory whenever a later step in the request needs the pixels.
 * The decoded size follows [NoUpscale]: an image larger than its box is reduced to cover
 * the box, and a smaller one keeps its own size and is scaled when drawn, which looks the same as
 * enlarging it while decoding but uses less memory (a 640 px cover in a 1,000 px box takes 1.6 MB
 * instead of 4 MB).
 */
internal object LeanArtwork {
    /** Covers the target box like a centre crop but never enlarges the source image. */
    object NoUpscale : com.bumptech.glide.load.resource.bitmap.DownsampleStrategy() {
        override fun getScaleFactor(sourceWidth: Int, sourceHeight: Int, requestedWidth: Int, requestedHeight: Int): Float {
            if (sourceWidth <= 0 || sourceHeight <= 0) return 1f
            val cover = maxOf(requestedWidth.toFloat() / sourceWidth, requestedHeight.toFloat() / sourceHeight)
            return min(1f, cover)
        }

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): SampleSizeRounding = SampleSizeRounding.QUALITY
    }

    /** Applies the rules to [request]; the caller's Compose image must use [ContentScale.Crop]. */
    fun <T> apply(request: RequestBuilder<T>): RequestBuilder<T> =
        request.dontTransform()
            .downsample(NoUpscale)
            .set(com.bumptech.glide.load.resource.bitmap.Downsampler.ALLOW_HARDWARE_CONFIG, true)

    /** The same rules as a request change for `GlideImage`; one shared instance keeps requests stable. */
    val transform: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable> = { request -> apply(request) }

    /**
     * [transform] for the large cover of a page: while [url] is on its way, the copy of the same
     * picture that was shown last, such as on the card that opened the page, stands in its place.
     */
    fun forPage(url: String): (RequestBuilder<Drawable>) -> RequestBuilder<Drawable> {
        val shown = SeenCovers.other(url) ?: return transform
        return { request ->
            val copy = request.clone().load(PlaybackArtwork.model(shown)).onlyRetrieveFromCache(true).dontAnimate()
            apply(request).thumbnail(apply(copy))
        }
    }
}

/**
 * The parts of [NetworkNoticeStore]'s state that artwork uses, held in one snapshot state for all
 * covers. Each cover reads it instead of collecting the store, so a list of covers starts no
 * collector per cover and recomposes only when one of these values changes.
 */
private object ArtworkNetwork {
    /** Connection state, whether only saved copies can be used, and the connectivity generation. */
    data class Value(val state: NetworkState, val offline: Boolean, val connectivityGeneration: Int)

    private fun of(banner: NetworkBannerState) = Value(banner.state, banner.offline, banner.connectivityGeneration)

    /** Created on first use on the main thread and kept for the life of the process. */
    val current: State<Value> by lazy {
        val holder = mutableStateOf(of(NetworkNoticeStore.state.value))
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            NetworkNoticeStore.state.collect { holder.value = of(it) }
        }
        holder
    }
}

/**
 * Primitive FIFO ring set backed by two flat [IntArray]s: an insertion-order ring buffer and an
 * open-addressed linear-probing hash table (with backward-shift deletion so no tombstones pile up).
 *
 * Replaces 6,000 boxed `Integer`s in a `ConcurrentHashMap` plus `ConcurrentLinkedQueue` (~480 KB
 * across ~18,000 objects) with 24 KB across two arrays.
 */
internal class SeenHashRing(
    private val capacity: Int = MAX_ENTRIES,
) {
    private val mask: Int
    private val table: IntArray
    private val order = IntArray(capacity)
    private var head = 0
    private var count = 0

    init {
        var size = 1
        while (size < capacity * 2) size = size shl 1
        mask = size - 1
        table = IntArray(size)
    }

    val size: Int get() = count

    private fun encode(hash: Int): Int = if (hash == 0) 1 else hash

    fun contains(hash: Int): Boolean {
        val key = encode(hash)
        var slot = key and mask
        while (true) {
            val cur = table[slot]
            if (cur == 0) return false
            if (cur == key) return true
            slot = (slot + 1) and mask
        }
    }

    fun add(hash: Int): Boolean {
        val key = encode(hash)
        var slot = key and mask
        while (true) {
            val cur = table[slot]
            if (cur == key) return false
            if (cur == 0) break
            slot = (slot + 1) and mask
        }
        if (count == capacity) {
            val oldest = order[head]
            removeFromTable(oldest)
            order[head] = key
            head = (head + 1) % capacity
            insertIntoTable(key)
        } else {
            val tail = (head + count) % capacity
            order[tail] = key
            count++
            table[slot] = key
        }
        return true
    }

    fun snapshot(): IntArray {
        val out = IntArray(count)
        for (i in 0 until count) {
            out[i] = order[(head + i) % capacity]
        }
        return out
    }

    private fun insertIntoTable(key: Int) {
        var slot = key and mask
        while (table[slot] != 0) slot = (slot + 1) and mask
        table[slot] = key
    }

    private fun removeFromTable(key: Int) {
        var slot = key and mask
        while (true) {
            val cur = table[slot]
            if (cur == 0) return
            if (cur == key) break
            slot = (slot + 1) and mask
        }
        // Backward-shift deletion keeps probe chains valid without tombstones.
        var hole = slot
        var next = (hole + 1) and mask
        while (true) {
            val cur = table[next]
            if (cur == 0) {
                table[hole] = 0
                return
            }
            val natural = cur and mask
            val wraps = if (hole <= next) natural <= hole || natural > next else natural <= hole && natural > next
            if (wraps) {
                table[hole] = cur
                hole = next
            }
            next = (next + 1) and mask
        }
    }

    companion object {
        const val MAX_ENTRIES = 2_048
    }
}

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

    private val ring = SeenHashRing(SeenHashRing.MAX_ENTRIES)

    @Volatile
    private var file: java.io.File? = null

    @Volatile
    private var saveScheduled = false

    private val writer = Workers.timer("spotishit-artwork-seen", Thread.MIN_PRIORITY)

    private fun load(context: android.content.Context) {
        if (file != null) return
        synchronized(this) {
            if (file != null) return
            val target = java.io.File(context.applicationContext.noBackupFilesDir, FILE)
            runCatching {
                if (target.isFile) {
                    target.forEachLine { line -> line.toIntOrNull()?.let { ring.add(it) } }
                }
            }
            file = target
        }
    }

    /**
     * Reads the file on the writer thread, so the first cover drawn after start-up does not read
     * it on the main thread. A cover that asks before the read has finished waits for it.
     */
    fun preload(context: android.content.Context) {
        if (file != null) return
        val app = context.applicationContext
        writer.execute { load(app) }
    }

    fun contains(context: android.content.Context, url: String): Boolean {
        if (url.isEmpty()) return false
        load(context)
        val hash = url.hashCode()
        return synchronized(this) { ring.contains(hash) }
    }

    fun add(context: android.content.Context, url: String) {
        if (url.isEmpty()) return
        load(context)
        val hash = url.hashCode()
        val added = synchronized(this) { ring.add(hash) }
        if (!added || saveScheduled) return
        saveScheduled = true
        writer.schedule({
            saveScheduled = false
            val target = file ?: return@schedule
            val snapshot = synchronized(this) { ring.snapshot() }
            runCatching {
                val temp = java.io.File(target.path + ".tmp")
                temp.bufferedWriter().use { out ->
                    for (entry in snapshot) {
                        out.write(entry.toString())
                        out.newLine()
                    }
                }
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
/** Static card background and shimmer palettes for [ArtworkLoadingPlaceholder]. */
private val ARTWORK_LOADING_CARD_BRUSH = Brush.linearGradient(
    colors = listOf(Color(0xFF1A1C24), Color(0xFF121319)),
)
private val ARTWORK_LOADING_SHIMMER_COMPACT = listOf(
    Color.Transparent,
    Color.White.copy(alpha = 0.08f),
    Color.White.copy(alpha = 0.14f),
    Color.White.copy(alpha = 0.08f),
    Color.Transparent,
)
private val ARTWORK_LOADING_SHIMMER_FULL = listOf(
    Color.Transparent,
    Color.White.copy(alpha = 0.07f),
    Color.White.copy(alpha = 0.12f),
    Color.White.copy(alpha = 0.07f),
    Color.Transparent,
)
private val ARTWORK_LOADING_BAR_ENVELOPE = floatArrayOf(0.55f, 0.85f, 1.0f, 0.85f, 0.55f)

/** Maximum time a loading placeholder animates before settling on a still frame. */
private const val ARTWORK_LOADING_MAX_ANIMATE_MS = 15_000L

@Composable
fun ArtworkLoadingPlaceholder(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val active = rememberAnimationsActive()
    var timedOut by remember { mutableStateOf(false) }
    val animating = active && !timedOut
    if (animating) {
        LaunchedEffect(Unit) {
            delay(ARTWORK_LOADING_MAX_ANIMATE_MS)
            timedOut = true
        }
    }

    val shimmerState: androidx.compose.runtime.State<Float>
    val pulseState: androidx.compose.runtime.State<Float>
    val waveState: androidx.compose.runtime.State<Float>
    if (animating) {
        val transition = rememberInfiniteTransition(label = "artwork-loading")
        shimmerState = transition.animateFloat(
            initialValue = -0.6f,
            targetValue = 1.6f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (compact) 1500 else 1700, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "shimmer",
        )
        pulseState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pulse",
        )
        waveState = transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wave",
        )
    } else {
        shimmerState = remember { mutableStateOf(-1f) }
        pulseState = remember { mutableStateOf(0.5f) }
        waveState = remember { mutableStateOf(0f) }
    }

    Box(
        modifier = modifier.background(ARTWORK_LOADING_CARD_BRUSH),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().redrawnAlone()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val minDim = min(w, h)
            val center = Offset(w / 2f, h / 2f)
            val shimmer = shimmerState.value
            val pulse = pulseState.value
            val wavePhase = waveState.value

            // Diagonal shimmer highlight sweeping across the card while actively animating.
            if (shimmer > -0.9f) {
                val band = minDim * 0.55f
                val startX = (w + band) * shimmer - band
                val startY = (h + band) * shimmer - band
                drawRect(
                    brush = Brush.linearGradient(
                        colors = if (compact) ARTWORK_LOADING_SHIMMER_COMPACT else ARTWORK_LOADING_SHIMMER_FULL,
                        start = Offset(startX, startY),
                        end = Offset(startX + band, startY + band),
                    ),
                )
            }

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
                for (i in 0 until barCount) {
                    val wave = 0.35f + 0.65f * ((sin(wavePhase + i * 0.95f) + 1f) * 0.5f)
                    val barH = minDim * 0.16f * ARTWORK_LOADING_BAR_ENVELOPE[i] * wave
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
    val network = ArtworkNetwork.current.value

    // Plain flags avoid allocating Compose MutableStates or recomposing already-seen covers when
    // Glide finishes loading from disk; only placeholder visibility and retries write snapshot state.
    val loaded = remember(cleanUrl) { booleanArrayOf(false) }
    val autoRetried = remember(cleanUrl, network.connectivityGeneration) { booleanArrayOf(false) }
    var showPlaceholder by remember(cleanUrl) { mutableStateOf(!seenBefore) }
    var retryGen by remember(cleanUrl) { mutableIntStateOf(0) }
    val resolvedModel = remember(cleanUrl, offlineVersion) { PlaybackArtwork.model(cleanUrl) }
    val cacheOnly = network.offline
    val requestHighRes = highRes && (cacheOnly || network.state == NetworkState.ONLINE)
    var failed by remember(resolvedModel, retryGen, cacheOnly, requestHighRes) { mutableStateOf(false) }
    // Online a list cover loads from its own address nearly always, so the requests for its copies
    // in other sizes are built only once that address has failed.
    var askCopies by remember(resolvedModel, retryGen, cacheOnly, requestHighRes) { mutableStateOf(false) }
    // The larger copy that may stand in for a list cover is missing more often than not. That says
    // nothing about the cover itself, which is still on its way; only its placeholder rests then.
    var noStandIn by remember(resolvedModel, retryGen, cacheOnly, requestHighRes) { mutableStateOf(false) }

    // Both waits below exist only while their condition holds, so a cover that has loaded, or
    // one shown before, runs no coroutine of its own.
    if (failed && !loaded[0] && !autoRetried[0] && !cacheOnly && network.state == NetworkState.ONLINE) {
        LaunchedEffect(retryGen, network.connectivityGeneration) {
            delay(2_000)
            autoRetried[0] = true
            retryGen++
        }
    }

    // Small covers use the shared animated placeholder from the first frame; only the large
    // Now Playing cover switches to its own fuller animation after a short wait.
    val showLoading = if (!compact && showPlaceholder && cleanUrl.isNotEmpty() && !cacheOnly && !failed) {
        var delayed by remember(cleanUrl, retryGen, cacheOnly, failed) { mutableStateOf(false) }
        LaunchedEffect(cleanUrl, retryGen) {
            delay(ARTWORK_LOADING_DELAY_MS)
            delayed = true
        }
        delayed
    } else {
        false
    }

    Box(modifier = modifier) {
        if (showPlaceholder || failed) {
            if (showLoading) {
                ArtworkLoadingPlaceholder(modifier = Modifier.fillMaxSize(), compact = compact)
            } else {
                // One shared painter with no bitmap; it moves only while it is on screen.
                Box(
                    Modifier
                        .fillMaxSize()
                        .paint(if (failed || noStandIn) ArtworkSkeleton.failed else artworkSkeleton(), contentScale = ContentScale.FillBounds),
                )
            }
        }
        if (cleanUrl.isNotEmpty()) {
            key(resolvedModel, retryGen, cacheOnly, requestHighRes, askCopies) {
                GlideImage(
                    modifier = Modifier.fillMaxSize(),
                    model = resolvedModel,
                    requestBuilderTransform = remember(resolvedModel, requestHighRes, retryGen, cacheOnly, askCopies) {
                        val typed: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable> = when {
                            requestHighRes -> NowArtwork.request(cleanUrl)
                            askCopies -> NowArtwork.cachedCopies(cleanUrl)
                            else -> NowArtwork.requestThumbnail(cleanUrl, cacheOnly)
                        }
                        val listener = object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean,
                            ): Boolean {
                                if (loaded[0]) return false
                                if (requestHighRes || cacheOnly || askCopies) {
                                    failed = true
                                } else if (model != resolvedModel) {
                                    // Known covers show no placeholder, so nothing changes for them.
                                    if (showPlaceholder) noStandIn = true
                                } else {
                                    failed = true
                                    askCopies = NowArtwork.hasCopies(cleanUrl)
                                }
                                return false
                            }

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean,
                            ): Boolean {
                                loaded[0] = true
                                if (showPlaceholder) showPlaceholder = false
                                if (failed) failed = false
                                ArtworkSeen.add(context, cleanUrl)
                                return false
                            }
                        }
                        { builder: RequestBuilder<Drawable> ->
                            typed(LeanArtwork.apply(builder).addListener(listener))
                        }
                    },
                    contentScale = ContentScale.Crop,
                    contentDescription = contentDescription,
                )
            }
        }
    }
}
