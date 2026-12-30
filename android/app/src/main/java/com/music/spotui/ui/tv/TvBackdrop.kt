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

@file:OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.tv

import android.content.Context
import android.util.Log
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** What a TV backdrop is resolved for. Each key resolves to the "About the artist" photo of one artist. */
sealed class TvBackdropKey {
    abstract val cacheKey: String

    /** A playlist: the artist of its first track. */
    data class Playlist(val id: String) : TvBackdropKey() {
        override val cacheKey: String get() = "pl:$id"
    }

    /** The user's Liked Songs: the artist of the most recently liked track. */
    object Liked : TvBackdropKey() {
        override val cacheKey: String get() = "liked"
    }

    /**
     * A track: its first credited artist. Tracks are keyed by that artist's name, so every track
     * of an artist shares one lookup and one cached photo.
     */
    data class Track(val spotifyTrackId: String, val artistName: String) : TvBackdropKey() {
        val firstArtist: String get() = artistName.split(',', '&').firstOrNull()?.trim().orEmpty()
        override val cacheKey: String get() = if (firstArtist.isNotBlank()) "an:${firstArtist.lowercase()}" else "tr:$spotifyTrackId"
    }

    /** An artist, by Spotify id when known, otherwise by name. */
    data class Artist(val id: String, val name: String) : TvBackdropKey() {
        override val cacheKey: String get() = if (id.isNotBlank()) "ar:$id" else "an:${name.lowercase()}"
    }

    companion object {
        /** Key for an album or any item that only carries a credited artist line. */
        fun forArtistLine(artists: String): TvBackdropKey? {
            val first = artists.split(',', '&').firstOrNull()?.trim().orEmpty()
            return if (first.isBlank()) null else Artist("", first)
        }
    }
}

/**
 * Resolves high-resolution artist photos for TV backdrops.
 *
 * The TV shows the artist's "About the artist" photo (the wide photo from the artist's about
 * page, see [Spotify.artistAboutImage]) behind whatever is focused, as large-screen music clients
 * do: for a playlist that is the artist of its first track. When an artist has no such photo, the
 * overview's first gallery image, header image and then avatar are used. Results are kept in memory and in a small preference file (seven days for
 * found images, one day for misses), requests for the same key are shared, and at most two
 * lookups run at once so a fast D-pad scroll cannot flood the catalog service. Every resolved
 * image is also fetched into the image disk cache, so showing it later needs no network request.
 */
object TvBackdrops {

    private const val TAG = "TvBackdrops"
    private const val PREFS = "spotishit_tv_backdrops_v7"
    private const val HIT_TTL_MS = 7L * 24 * 60 * 60 * 1000
    private const val MISS_TTL_MS = 24L * 60 * 60 * 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(2)
    private val memory = ConcurrentHashMap<String, String>()
    private val artistHeaders = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String>>()

    // Whether this process has removed expired entries from the stored backdrops yet.
    @Volatile private var pruned = false

    /** Returns a cached backdrop without any network request, or null when none is known. */
    fun cached(context: Context, key: TvBackdropKey): String? {
        memory[key.cacheKey]?.let { return it.ifBlank { null } }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key.cacheKey, null) ?: return null
        val url = raw.substringBefore('\t')
        val at = raw.substringAfter('\t', "0").toLongOrNull() ?: 0L
        val ttl = if (url.isBlank()) MISS_TTL_MS else HIT_TTL_MS
        // A time ahead of now was stored while the television had a wrong date.
        if (System.currentTimeMillis() - at !in 0..ttl) return null
        memory[key.cacheKey] = url
        return url.ifBlank { null }
    }

    /** Resolves the backdrop for [key], returning an empty string when the artist has no image. */
    suspend fun resolve(context: Context, key: TvBackdropKey): String {
        cached(context, key)?.let { return it }
        memory[key.cacheKey]?.let { return it }
        val existing = inFlight[key.cacheKey]
        if (existing != null) return existing.await()
        val deferred = CompletableDeferred<String>()
        val raced = inFlight.putIfAbsent(key.cacheKey, deferred)
        if (raced != null) return raced.await()
        val app = context.applicationContext
        // The lookup runs in this object's scope: when the caller's screen goes away the request
        // still finishes and its result is cached for the next visit.
        scope.launch {
            var url = ""
            try {
                val result = try {
                    permits.withPermit { lookup(app, key) }
                } catch (error: Exception) {
                    Log.d(TAG, "lookup ${key.cacheKey} failed: ${error.message}")
                    null
                }
                url = result.orEmpty()
                Log.i(TAG, "resolved ${key.cacheKey} -> ${if (result == null) "failed" else url.ifBlank { "none" }.take(80)}")
                // Network failures are not remembered, so the next focus tries again.
                if (result != null) store(app, key, url)
                if (url.isNotBlank()) warmImage(app, url)
            } catch (error: Exception) {
                Log.d(TAG, "keeping ${key.cacheKey} failed: ${error.message}")
            } finally {
                inFlight.remove(key.cacheKey)
                deferred.complete(url)
            }
        }
        return deferred.await()
    }

    /** Resolves [keys] in the background, one after another, so later focus changes are instant. */
    fun prefetch(context: Context, keys: List<TvBackdropKey>) {
        if (keys.isEmpty()) return
        val app = context.applicationContext
        val limit = if (TvPerf.lowEnd) 4 else 12
        scope.launch {
            for (key in keys.distinctBy { it.cacheKey }.take(limit)) {
                if (cached(app, key) != null) continue
                runCatching { resolve(app, key) }
                delay(120L)
            }
        }
    }

    /** Downloads [url] into the image disk cache at backdrop size, without decoding it. */
    private fun warmImage(context: Context, url: String) {
        runCatching {
            Glide.with(context).downloadOnly().load(TvImages.sized(url, TvPerf.backdropWidthPx)).submit()
        }
    }

    /**
     * Decodes [url] into the image memory cache at the size and with the crop the backdrop draws it,
     * so the backdrop can switch to it in the same frame. Waits at most [timeoutMs].
     */
    suspend fun decodeForDisplay(context: Context, url: String, timeoutMs: Long = 2_500L) {
        if (url.isBlank()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val requests = Glide.with(context.applicationContext)
                val base = requests
                    .load(TvImages.sized(url, TvPerf.backdropWidthPx))
                    .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                    .optionalCenterCrop()
                val request = if (TvPerf.lowEnd) base.format(DecodeFormat.PREFER_RGB_565) else base
                val picture = request.submit(TvPerf.backdropWidthPx, TvPerf.backdropHeightPx)
                try {
                    picture.get(timeoutMs, TimeUnit.MILLISECONDS)
                } finally {
                    requests.clear(picture)
                }
            }
        }
    }

    private fun store(context: Context, key: TvBackdropKey, url: String) {
        memory[key.cacheKey] = url
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        if (!pruned) {
            pruned = true
            pruneExpired(prefs, edit)
        }
        // Written after the pruning, so this entry is kept even if an expired copy was removed.
        edit.putString(key.cacheKey, url + "\t" + System.currentTimeMillis()).apply()
    }

    /**
     * Removes stored backdrops whose time limit has passed. The file is read whole and rewritten
     * on every change, so without this it would keep one entry for every artist ever shown.
     */
    private fun pruneExpired(prefs: android.content.SharedPreferences, edit: android.content.SharedPreferences.Editor) {
        val now = System.currentTimeMillis()
        for ((name, value) in prefs.all) {
            val raw = value as? String
            if (raw == null) {
                edit.remove(name)
                continue
            }
            val url = raw.substringBefore('\t')
            val at = raw.substringAfter('\t', "0").toLongOrNull() ?: 0L
            val ttl = if (url.isBlank()) MISS_TTL_MS else HIT_TTL_MS
            if (now - at > ttl) edit.remove(name)
        }
    }

    /** Returns the artist header URL, an empty string when none exists, or null on a failed request. */
    private suspend fun lookup(context: Context, key: TvBackdropKey): String? {
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return null
        val artistId: String = when (key) {
            is TvBackdropKey.Playlist -> {
                val page = Spotify.playlistTracks(key.id, limit = 1, offset = 0).getOrElse { return null }
                page.items.firstOrNull()?.track?.artists?.firstOrNull()?.id.orEmpty()
            }
            TvBackdropKey.Liked -> {
                val page = Spotify.likedSongs(limit = 1, offset = 0).getOrElse { return null }
                page.items.firstOrNull()?.track?.artists?.firstOrNull()?.id.orEmpty()
            }
            is TvBackdropKey.Track -> {
                // The artist search answers quickly; the track endpoint, which is often rate
                // limited, is used only when the search finds no artist.
                val found = if (key.firstArtist.isNotBlank()) searchArtistId(key.firstArtist).orEmpty() else ""
                found.ifBlank {
                    if (key.spotifyTrackId.isBlank()) return ""
                    Spotify.track(key.spotifyTrackId).getOrNull()?.artists?.firstOrNull()?.id ?: return null
                }
            }
            is TvBackdropKey.Artist -> key.id.ifBlank { searchArtistId(key.name) ?: return null }
        }
        if (artistId.isBlank()) return ""
        return artistHeader(artistId)
    }

    private suspend fun searchArtistId(name: String): String? {
        val clean = name.split(',', '&').firstOrNull()?.trim().orEmpty()
        if (clean.isBlank()) return ""
        val hits = Spotify.search(clean, types = listOf("artist"), limit = 5).getOrElse { return null }
            .artists?.items.orEmpty()
        return (hits.firstOrNull { it.name.equals(clean, ignoreCase = true) } ?: hits.firstOrNull())?.id.orEmpty()
    }

    private suspend fun artistHeader(artistId: String): String? {
        artistHeaders[artistId]?.let { return it }
        // The "About the artist" photo comes from its own endpoint; the overview is the fallback.
        Spotify.artistAboutImage(artistId)?.let { about ->
            artistHeaders[artistId] = about
            return about
        }
        val overview = Spotify.artistOverview(artistId).getOrElse { return null }
        // The widest source of each image is the original photo; the decoder scales it to the
        // screen. The gallery photo is the one the artist profile shows under "About the artist".
        val gallery = overview.galleryImages.maxByOrNull { it.width ?: 0 }?.url.orEmpty()
        val header = overview.headerImages.maxByOrNull { it.width ?: 0 }?.url.orEmpty()
        val avatar = overview.avatarImages.maxByOrNull { it.width ?: 0 }?.url.orEmpty()
        val url = gallery.ifBlank { header }.ifBlank { avatar }
        artistHeaders[artistId] = url
        return url
    }
}

/**
 * Resolves the backdrop for [key].
 *
 * A backdrop that is already known is shown at once. Otherwise the current image stays on screen
 * while the artist photo is looked up (after the focus has rested for
 * [TvPerf.backdropDebounceMs]) and decoded, and the backdrop then switches to it in one step, so
 * the item's own artwork never flashes in between. [fallback] is shown only when nothing else is
 * on screen yet or the artist has no photo.
 */
@Composable
fun rememberTvBackdrop(key: TvBackdropKey?, fallback: String): State<String> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(key?.let { TvBackdrops.cached(context, it) } ?: fallback) }
    LaunchedEffect(key?.cacheKey, fallback) {
        if (key == null) {
            state.value = fallback
            return@LaunchedEffect
        }
        val cached = TvBackdrops.cached(context, key)
        if (cached != null) {
            state.value = cached
            return@LaunchedEffect
        }
        if (state.value.isBlank()) state.value = fallback
        delay(TvPerf.backdropDebounceMs)
        val resolved = TvBackdrops.resolve(context, key).ifBlank { fallback }
        TvBackdrops.decodeForDisplay(context, resolved)
        state.value = resolved
    }
    return state
}

/**
 * Full-screen backdrop: the artwork fills the right part of the screen and fades into the themed
 * background on the left and at the bottom, so text and cards on the left stay readable.
 *
 * The scrim is drawn in the same layer as the image, so the whole backdrop costs one full-screen
 * pass plus the image. On low-end devices the image is decoded at half the panel resolution in
 * RGB_565 and replaced without a crossfade.
 */
@Composable
fun TvBackdropLayer(
    url: String,
    modifier: Modifier = Modifier,
    widthFraction: Float = 0.76f,
    leftFade: Float = 0.55f,
    bottomFade: Float = 0.45f,
    artworkAlpha: Float = 1f,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val base = TvColors.background()
    Box(modifier = modifier.fillMaxSize().background(base)) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .fillMaxWidth(widthFraction),
        ) {
            if (TvPerf.crossfadeBackdrops) {
                Crossfade(targetState = url, animationSpec = tween(380), label = "tv-backdrop") { target ->
                    TvBackdropImage(target, artworkAlpha)
                }
            } else {
                TvBackdropImage(url, artworkAlpha)
            }
        }
        // The fades cover the whole screen and use only the background colour, so the photo melts
        // into the background on every side without a visible edge where the image area begins.
        // Each fade follows an eased curve (many stops) instead of a few linear steps.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val imageLeft = size.width * (1f - widthFraction)
                    val fadeEnd = imageLeft + size.width * widthFraction * leftFade * 1.15f
                    val horizontal = Brush.horizontalGradient(
                        *easedStops(base, fromAlpha = 1f, toAlpha = 0f, start = imageLeft / size.width, end = (fadeEnd / size.width).coerceAtMost(1f)),
                    )
                    val top = Brush.verticalGradient(
                        *easedStops(base, fromAlpha = 0.55f, toAlpha = 0f, start = 0f, end = 0.30f),
                    )
                    val bottom = Brush.verticalGradient(
                        *easedStops(base, fromAlpha = 0f, toAlpha = 1f, start = 1f - bottomFade, end = 1f),
                    )
                    val mirrored = layoutDirection == LayoutDirection.Rtl
                    onDrawBehind {
                        // The photo is at the end of the line, on the left in a mirrored layout.
                        scale(if (mirrored) -1f else 1f, 1f) { drawRect(horizontal) }
                        drawRect(top)
                        drawRect(bottom)
                    }
                },
        )
        content()
    }
}

/**
 * Gradient stops that move [color]'s alpha from [fromAlpha] at [start] to [toAlpha] at [end]
 * along a smoothstep curve, holding the end values outside that range. Twelve steps are enough
 * for the eye to see one continuous fade on a television.
 */
private fun easedStops(color: Color, fromAlpha: Float, toAlpha: Float, start: Float, end: Float): Array<Pair<Float, Color>> {
    val steps = 12
    val stops = ArrayList<Pair<Float, Color>>(steps + 3)
    val s = start.coerceIn(0f, 1f)
    val e = end.coerceIn(s, 1f)
    if (s > 0f) stops += 0f to color.copy(alpha = fromAlpha)
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        val eased = t * t * (3f - 2f * t)
        val alpha = fromAlpha + (toAlpha - fromAlpha) * eased
        stops += (s + (e - s) * t) to color.copy(alpha = alpha.coerceIn(0f, 1f))
    }
    if (e < 1f) stops += 1f to color.copy(alpha = toAlpha)
    return stops.toTypedArray()
}

/** Decodes a tiny hardware cover for full-screen ambient TV backdrops without GPU blur surfaces. */
internal val TV_AMBIENCE_TRANSFORM: (com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable>) -> com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> = { request ->
    com.music.spotui.ui.components.LeanArtwork.apply(request).override(24, 24)
}

@Composable
private fun TvBackdropImage(url: String, alpha: Float) {
    if (url.isBlank()) return
    val model = remember(url) { TvImages.sized(url, TvPerf.backdropWidthPx) }
    // A light blur softens the photo behind text, as large-screen music clients do. The GPU applies
    // it (API 31 and later) to the full-resolution image, so detail is kept; low-end devices and
    // older Android versions draw the photo unblurred.
    val softened = if (TvPerf.blurBackdrops) {
        Modifier.fillMaxSize().blur(TvPerf.backdropBlur, BlurredEdgeTreatment.Rectangle)
    } else {
        Modifier.fillMaxSize()
    }
    GlideImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = Alignment.TopCenter,
        alpha = alpha,
        modifier = softened,
        requestBuilderTransform = { request ->
            val sized = request
                .override(TvPerf.backdropWidthPx, TvPerf.backdropHeightPx)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            if (TvPerf.lowEnd) sized.format(DecodeFormat.PREFER_RGB_565) else sized
        },
    )
}

/**
 * Background made from an artwork's colours instead of a photo, as the Now Playing card and the
 * lyrics screen use: the artwork itself heavily blurred (where the GPU can blur), two soft glows
 * in its vivid and muted tones, and a dark scrim that keeps white text readable on any cover.
 */
@Composable
fun TvCoverAmbience(
    coverUri: String,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val base = TvColors.background()
    val tones = rememberArtworkTones(coverUri)
    Box(modifier = modifier.fillMaxSize().background(base)) {
        if (TvPerf.blurBackdrops && coverUri.isNotBlank()) {
            // Decode a tiny 24 x 24 hardware copy and rely on GPU bilinear upscaling so the
            // full-screen ambient backdrop needs no full-screen RenderEffect blur scratch surface.
            GlideImage(
                model = TvImages.sized(coverUri, 480),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.45f,
                requestBuilderTransform = TV_AMBIENCE_TRANSFORM,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val deep = androidx.compose.ui.graphics.lerp(base, Color.Black, 0.45f)
                    val top = Brush.radialGradient(
                        colorStops = ambienceGlow(androidx.compose.ui.graphics.lerp(tones.vivid, deep, 0.30f), 0.80f),
                        center = androidx.compose.ui.geometry.Offset(size.width * 0.15f, size.height * 0.10f),
                        radius = size.maxDimension * 0.70f,
                    )
                    val bottom = Brush.radialGradient(
                        colorStops = ambienceGlow(androidx.compose.ui.graphics.lerp(tones.muted, deep, 0.25f), 0.85f),
                        center = androidx.compose.ui.geometry.Offset(size.width * 0.90f, size.height * 1.0f),
                        radius = size.maxDimension * 0.75f,
                    )
                    val scrim = Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.30f), Color.Black.copy(alpha = 0.48f)),
                    )
                    onDrawBehind {
                        drawRect(top)
                        drawRect(bottom)
                        drawRect(scrim)
                    }
                },
        )
        content()
    }
}

/** Radial stops from [color] at [alpha] to transparent along a smoothstep curve (no visible ring). */
private fun ambienceGlow(color: Color, alpha: Float): Array<Pair<Float, Color>> =
    Array(13) { i ->
        val t = i / 12f
        val eased = 1f - t * t * (3f - 2f * t)
        t to color.copy(alpha = alpha * eased)
    }
