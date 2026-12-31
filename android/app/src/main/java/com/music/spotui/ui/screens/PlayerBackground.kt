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

package com.music.spotui.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.di.Palette
import com.music.spotui.dj.DjUi
import com.music.spotui.power.PowerMode
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.components.songCard
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.nowplaying.canvasInWideWindow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.vibes.BlurredCover
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.PlayerBackdrop
import com.music.spotui.vibes.drawPlayerBackdrop
import kotlinx.coroutines.delay

// What lies behind the cover and the controls of Now Playing: the colour of the cover, the Canvas and the backdrop.

/** Delay before the animated backdrop is built on low-end phones, so the opening transition runs first. */
private const val LOW_END_BACKDROP_DELAY_MS = 300L

/** The colour of the picture at [cover], which is the app's own until the picture was looked at. */
@Composable
internal fun rememberCoverColour(player: PlayerViewModel, cover: String): State<Color> {
    val context = LocalContext.current
    val raw = remember(cover) { mutableStateOf(Palette.known(cover) ?: Color(AppBackground.toArgb())) }
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) {
            Palette().extractSecondColorFromCoverUrl(context = context, cover) { colour ->
                if (player.currentSongCoverUri.value == cover) raw.value = colour
            }
        }
    }
    // The DJ's tint is applied when the colour is read, so it follows the DJ as it speaks.
    return remember(raw) { derivedStateOf { Color(DjUi.tint(raw.value.value.toLong()).toULong()) } }
}

/** The style and the colours behind Now Playing. */
internal class PlayerGround(val style: PlayerBackdrop, private val cover: State<Color>, private val accent: Color, val page: Color) {
    /** Paints the style without its moving parts. */
    val still: Modifier = if (style == PlayerBackdrop.LIVING) {
        Modifier.drawWithCache {
            val colours = Brush.verticalGradient(colors = listOf(songCard(cover.value, page), page), startY = 100f)
            onDrawBehind { drawRect(colours) }
        }
    } else {
        Modifier.drawBehind { drawPlayerBackdrop(style, cover.value, accent, page) }
    }
}

@Composable
internal fun rememberPlayerGround(cover: State<Color>): PlayerGround {
    val context = LocalContext.current
    // Extreme battery mode keeps Now Playing pure black: no cover colour and no backdrop.
    val black = remember { PowerMode.extreme(context) }
    val style = if (black) PlayerBackdrop.PLAIN else PageStyles.current.playerBackdrop
    val accent = accentOnDark(AppPalette)
    // The title and the controls are white, so a light page colour is darkened here.
    val page = AppBackground.let { if (it.luminance() > 0.3f) lerp(it, Color.Black, 0.8f) else it }
    return remember(style, cover, accent, page) { PlayerGround(style, cover, accent, page) }
}

/**
 * The layers between the [ground] and the controls. In a window that is [wide] a Canvas may stand in the middle of
 * the page, with the blurred [cover] around it. The moving backdrop is drawn at its own pace while it is [alone].
 */
@Composable
internal fun PlayerLayers(
    stage: CanvasStage,
    ground: PlayerGround,
    cover: String,
    wide: Boolean,
    inPane: Boolean,
    lowEndDevice: Boolean,
    alone: Boolean,
) {
    // On slow phones the animated backdrop is built after the opening transition has run.
    var backdropReady by remember { mutableStateOf(!lowEndDevice) }
    LaunchedEffect(Unit) {
        if (!backdropReady) {
            delay(LOW_END_BACKDROP_DELAY_MS)
            backdropReady = true
        }
    }
    val canvasPlace = if (wide) Modifier.fillMaxSize().canvasInWideWindow() else Modifier.fillMaxSize()
    val aroundCanvas = wide && stage.showing && (!inPane || NowPlayingPane.fillsWindow)
    if (aroundCanvas || (ground.style == PlayerBackdrop.BLUR && !stage.showing)) {
        BlurredCover(cover, ground.page, reach = 1f, Modifier.fillMaxSize())
    }
    if (stage.kept != null) {
        Image(bitmap = stage.kept, contentDescription = null, contentScale = ContentScale.Crop, modifier = canvasPlace)
    }
    if (stage.mounted && stage.player != null) {
        val hidden = stage.hidden
        key(stage.player) {
            CanvasVideo(stage.player, stage.hold, onHidden = { hidden.value = it }, modifier = canvasPlace)
        }
    }
    if (stage.showing || stage.leaving) Box(Modifier.fillMaxSize().background(CanvasShade))
    val living = backdropReady && ground.style == PlayerBackdrop.LIVING &&
        (stage.cover || (stage.showing && stage.veiled && stage.coverSeen.value))
    if (living) {
        Box(if (stage.mounted) Modifier.graphicsLayer { alpha = stage.veil.value } else Modifier) {
            SpicyBackdropHook.render(alone = alone && !stage.mounted)
        }
    }
    if (stage.mounted && stage.veiled && !living && ground.style != PlayerBackdrop.BLUR) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = stage.veil.value }.then(ground.still))
    }
}

/** Dark enough behind the title and the times for a white video. */
private val CanvasShade = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.50f),
    0.33f to Color.Black.copy(alpha = 0.10f),
    0.50f to Color.Black.copy(alpha = 0.18f),
    0.64f to Color.Black.copy(alpha = 0.56f),
    1f to Color.Black.copy(alpha = 0.85f),
)
