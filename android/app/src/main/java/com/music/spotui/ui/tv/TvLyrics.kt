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
import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.PartialAndroidView
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Background tones taken from the artwork: a vivid tone for the upper glow and a muted tone for
 * the lower glow. Both are mixed into the theme background, so the stage stays dark.
 */
internal data class TvArtworkTones(val vivid: Color, val muted: Color)

// Tones already extracted, so a screen that shows the same artwork again is tinted at once.
private val toneCache = android.util.LruCache<String, TvArtworkTones>(96)

/** Loads a 96 pixel copy of [url] and extracts its tones off the main thread. */
@Composable
internal fun rememberArtworkTones(url: String): TvArtworkTones {
    val context = LocalContext.current
    val accent = TvColors.accent()
    var tones by remember(url) { mutableStateOf(toneCache.get(url) ?: TvArtworkTones(accent, accent)) }
    LaunchedEffect(url) {
        if (url.isBlank() || toneCache.get(url) != null) return@LaunchedEffect
        val bitmap: Bitmap? = withContext(Dispatchers.IO) {
            runCatching {
                Glide.with(context.applicationContext).asBitmap().load(TvImages.sized(url, 96)).submit(96, 96).get()
            }.getOrNull()
        }
        if (bitmap != null) {
            val palette = withContext(Dispatchers.Default) { runCatching { Palette.from(bitmap).maximumColorCount(12).generate() }.getOrNull() }
            if (palette != null) {
                val fallback = palette.getDominantColor(accent.toArgb())
                val vivid = palette.vibrantSwatch?.rgb ?: palette.lightVibrantSwatch?.rgb ?: fallback
                val muted = palette.darkVibrantSwatch?.rgb ?: palette.mutedSwatch?.rgb ?: palette.darkMutedSwatch?.rgb ?: fallback
                tones = TvArtworkTones(Color(vivid), Color(muted))
                toneCache.put(url, tones)
            }
        }
    }
    return tones
}

/**
 * Full-screen lyrics on the TV, in a wide two-column layout:
 * artwork, progress, title and artist on the left, the synced lyrics on the right, over a dark
 * background tinted with the artwork's colours.
 *
 * The lyrics are rendered by the same Spicy lyrics view as the phone, so word timing, the user's
 * lyric size, alignment, spacing, dimming, blur and offset settings (synced from the phone) apply.
 * The background is drawn once per track rather than animated, which keeps the stage smooth on
 * low-end televisions. Remote keys: Center plays or pauses, Left and Right seek ten seconds,
 * Back closes.
 */
@Composable
fun TvLyricsStage(
    title: String,
    artist: String,
    album: String,
    coverUri: String,
    isPlaying: Boolean,
    shuffleOn: Boolean,
    smartShuffle: Boolean = false,
    repeat: com.music.spotui.di.TrackRepeat,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tones = rememberArtworkTones(coverUri)
    val base = TvColors.background()
    val focus = remember { FocusRequester() }
    val currentClose by rememberUpdatedState(onClose)
    val playing by rememberUpdatedState(isPlaying)

    // A control bar (close, previous, play or pause, next, shuffle, repeat) appears when Up, Down
    // or Select is pressed and hides again after two seconds without input, when the stage takes
    // the focus back. Left and Right keep seeking while the bar is hidden.
    var controlsVisible by remember { mutableStateOf(false) }
    var inputTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val controlsFocus = remember { FocusRequester() }
    LaunchedEffect(controlsVisible, inputTick) {
        if (!controlsVisible) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000L)
        controlsVisible = false
        runCatching { focus.requestFocus() }
    }
    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            kotlinx.coroutines.delay(40L)
            runCatching { controlsFocus.requestFocus() }
        }
    }

    // The stage keeps the remote's focus for as long as it is open, including across track
    // changes, so Back always reaches it.
    // While the control bar is shown its buttons keep the focus, so Next can be pressed again.
    LaunchedEffect(title) { if (!controlsVisible) runCatching { focus.requestFocus() } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val deep = lerp(base, Color.Black, 0.55f)
                // Each glow fades along an eased curve with many stops, so no ring is visible where
                // it ends.
                val glowTop = Brush.radialGradient(
                    *softGlow(lerp(tones.vivid, deep, 0.35f), 0.85f),
                    center = Offset(size.width * 0.18f, size.height * 0.05f),
                    radius = size.maxDimension * 0.62f,
                )
                val glowBottom = Brush.radialGradient(
                    *softGlow(lerp(tones.muted, deep, 0.25f), 0.9f),
                    center = Offset(size.width * 0.82f, size.height * 1.0f),
                    radius = size.maxDimension * 0.70f,
                )
                onDrawBehind {
                    drawRect(deep)
                    drawRect(glowTop)
                    drawRect(glowBottom)
                }
            }
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                inputTick++
                if (controlsVisible) {
                    // The bar's buttons handle the keys; Back still closes the lyrics.
                    if (event.key == Key.Back || event.key == Key.Escape) {
                        if (event.nativeKeyEvent.repeatCount == 0) currentClose()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionUp, Key.DirectionDown -> {
                        if (event.nativeKeyEvent.repeatCount == 0) controlsVisible = true
                        true
                    }
                    Key.MediaPlayPause -> {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            if (playing) SongPlayer.pause() else SongPlayer.play()
                        }
                        true
                    }
                    Key.DirectionLeft -> {
                        SongPlayer.seekTo((SongPlayer.getCurrentPosition() - 10_000L).coerceAtLeast(0L))
                        true
                    }
                    Key.DirectionRight -> {
                        val duration = SongPlayer.getDuration()
                        val current = SongPlayer.getCurrentPosition()
                        val target = current + 10_000L
                        SongPlayer.seekTo(if (duration > 0L) target.coerceAtMost((duration - 1_000L).coerceAtLeast(current)) else target)
                        true
                    }
                    Key.Back, Key.Escape -> {
                        if (event.nativeKeyEvent.repeatCount == 0) currentClose()
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        // Where ambient backdrops are enabled, decode a tiny 24 x 24 cover and rely on GPU
        // bilinear upscaling instead of running a full-screen 64 dp RenderEffect blur pass.
        if (TvPerf.blurBackdrops && coverUri.isNotBlank()) {
            com.bumptech.glide.integration.compose.GlideImage(
                model = TvImages.sized(coverUri, 640),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                alpha = 0.55f,
                requestBuilderTransform = TV_AMBIENCE_TRANSFORM,
                modifier = Modifier.fillMaxSize(),
            )
            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 40.dp)) {
            val artSize = min(maxHeight - 150.dp, maxWidth * 0.34f).coerceAtLeast(160.dp)
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.width(artSize),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TvImage(
                        model = coverUri,
                        size = artSize,
                        shape = RoundedCornerShape(10.dp),
                        contentDescription = title,
                        modifier = Modifier.size(artSize),
                    )
                    Spacer(Modifier.height(16.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        TvProgressLine(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = Lang.name(title),
                        color = Color.White,
                        fontFamily = AppTitle,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = Lang.name(artist),
                        color = Color.White.copy(alpha = 0.72f),
                        fontFamily = AppSans,
                        fontSize = 17.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(48.dp))
                TvSpicyLyricsView(
                    title = title,
                    artist = artist,
                    album = album,
                    onClose = onClose,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = controlsVisible,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(if (TvPerf.animateFocus) 180 else 1)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(if (TvPerf.animateFocus) 260 else 1)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            TvLyricsControls(
                isPlaying = isPlaying,
                shuffleOn = shuffleOn,
                smartShuffle = smartShuffle,
                repeat = repeat,
                playFocus = controlsFocus,
                onClose = onClose,
                onPrevious = onPrevious,
                onNext = onNext,
                onShuffle = onShuffle,
                onRepeat = onRepeat,
            )
        }
    }
}

/** The lyrics control bar: close, previous, play or pause, next, shuffle and repeat. */
@Composable
private fun TvLyricsControls(
    isPlaying: Boolean,
    shuffleOn: Boolean,
    smartShuffle: Boolean = false,
    repeat: com.music.spotui.di.TrackRepeat,
    playFocus: FocusRequester,
    onClose: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))))
            .padding(top = 48.dp, bottom = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvLyricsButton(androidx.compose.material.icons.Icons.Filled.Close, "Close lyrics", onClick = onClose)
            Spacer(Modifier.width(18.dp))
            TvLyricsButton(TvGlyphs.shuffle(smartShuffle), "Shuffle", active = shuffleOn, onClick = onShuffle)
            TvLyricsButton(TvIcons.Previous, "Previous", onClick = onPrevious)
            Box(modifier = Modifier.focusRequester(playFocus)) {
                TvFocusCircleButton(
                    onClick = { if (isPlaying) SongPlayer.pause() else SongPlayer.play() },
                    size = 60.dp,
                    containerColor = Color.White,
                    focusedContainerColor = Color.White,
                    contentColor = Color(0xFF0E1114),
                    focusedContentColor = Color(0xFF0E1114),
                ) { tint, _ ->
                    Icon(
                        imageVector = if (isPlaying) TvIcons.Pause else TvIcons.Play,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = tint,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            TvLyricsButton(TvIcons.Next, "Next", onClick = onNext)
            TvLyricsButton(TvGlyphs.repeat(repeat), repeat.label, active = repeat != com.music.spotui.di.TrackRepeat.OFF, onClick = onRepeat)
        }
    }
}

@Composable
private fun TvLyricsButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    TvFocusCircleButton(
        onClick = onClick,
        size = 48.dp,
        containerColor = Color.White.copy(alpha = if (active) 0.24f else 0.14f),
        contentColor = if (active) TvColors.accent() else Color.White,
    ) { tint, _ ->
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
    }
}

/**
 * Hosts the shared Spicy lyrics view. It never takes D-pad focus; the stage handles the keys.
 * Should the lyrics view still receive a key (for example after it was touched), the host closes
 * the stage on Back and Escape instead of passing the key on.
 */
@Composable
private fun TvSpicyLyricsView(
    title: String,
    artist: String,
    album: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val close = rememberUpdatedState(onClose)
    val action = remember { Runnable { close.value() } }
    PartialAndroidView(
        modifier = modifier,
        factory = { ctx: Context ->
            TvLyricsHost(ctx) { close.value() }.apply {
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                isFocusable = false
                val lyrics = SpicyLyrics.build(ctx, false, action, title, artist, album)
                lyrics.isFocusable = false
                addView(lyrics, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        },
        update = { host ->
            val lyrics = host.getChildAt(0)
            if (lyrics != null) SpicyLyrics.bind(lyrics, title, artist, album, action)
        },
    )
}

/** Radial stops from [color] at [alpha] to transparent along a smoothstep curve. */
private fun softGlow(color: Color, alpha: Float): Array<Pair<Float, Color>> =
    Array(13) { i ->
        val t = i / 12f
        val eased = 1f - t * t * (3f - 2f * t)
        t to color.copy(alpha = alpha * eased)
    }

/** Lyrics host layout that turns Back and Escape into [onBack]. */
private class TvLyricsHost(context: Context, private val onBack: () -> Unit) : FrameLayout(context) {
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        if (code == android.view.KeyEvent.KEYCODE_BACK || code == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) onBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * Slim progress line with elapsed and total time. It polls the player twice a second and only
 * the line, and a time that changes, are drawn again.
 */
@Composable
internal fun TvProgressLine(modifier: Modifier = Modifier) {
    val clock = rememberPlaybackClock(500L)
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .redrawnAlone()
                .drawWithCache {
                    val track = Color.White.copy(alpha = 0.22f)
                    onDrawBehind {
                        val c = clock.value
                        val fraction = if (c.durationMs > 0L) (c.positionMs.toFloat() / c.durationMs).coerceIn(0f, 1f) else 0f
                        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
                        drawRoundRect(track, cornerRadius = r)
                        drawRoundRect(Color.White, size = size.copy(width = size.width * fraction), cornerRadius = r)
                    }
                },
        )
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val position by remember { derivedStateOf { formatTvClock(clock.value.positionMs) } }
            val duration by remember { derivedStateOf { formatTvClock(clock.value.durationMs) } }
            Text(position, modifier = Modifier.redrawnAlone(), color = Color.White.copy(alpha = 0.7f), fontFamily = AppSans, fontSize = 12.sp)
            Text(duration, modifier = Modifier.redrawnAlone(), color = Color.White.copy(alpha = 0.7f), fontFamily = AppSans, fontSize = 12.sp)
        }
    }
}
