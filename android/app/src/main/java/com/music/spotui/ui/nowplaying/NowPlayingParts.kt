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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.screens.CanvasPreload
import com.music.spotui.ui.screens.rememberCanvasPreload
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.ReadingWidth
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.video.VideoIcons
import kotlin.math.roundToInt

/** The widest the title, the seek bar and the buttons of Now Playing get, with the space at their sides. */
private val ControlsWidth = 796.dp

/** The widest the lyrics and the other cards below the buttons get, with the space at their sides. */
internal val PlayerCardsWidth = 840.dp

/** The largest cover in a wide window, with the space around it. */
internal val WideCoverSize = 480.dp

/** The place of the music video in a wide window: in the shape of a video, and wider than the cover it replaces. */
internal fun Modifier.videoInWideWindow(): Modifier =
    sizeIn(maxWidth = ReadingWidth, maxHeight = WideCoverSize).aspectRatio(16f / 9f)

/** A Canvas is made for a phone's screen, which is this wide for its height. */
private const val CANVAS_SHAPE = 9f / 16f

/** Up to this shape a Canvas fills the page; a wider page crops too much of it. */
private const val FILLED_SHAPE = 0.7f

/** The Canvas of the current track, which is played while [onPlayer] tells that Now Playing is open. */
@Composable
internal fun rememberPlayerCanvas(onPlayer: Boolean): CanvasPreload {
    val player: PlayerViewModel = hiltViewModel()
    val songId = player.currentSongId.value
    val queue = player.queue.value
    val index = player.currentSongIndex.value.takeIf { queue.getOrNull(it)?.id == songId }
        ?: queue.indexOfFirst { it.id == songId }
    return rememberCanvasPreload(
        trackId = queue.getOrNull(index)?.spotifyTrackId.orEmpty(),
        nextTrackId = if (index >= 0) queue.getOrNull(index + 1)?.spotifyTrackId.orEmpty() else "",
        viewModel = player,
        active = onPlayer,
        playing = player.currentSongPlayingState.value,
    )
}

/**
 * Whether full-screen lyrics cover Now Playing. The pane shares this with the window, which gives
 * the lyrics its whole size; a page keeps it as saved state, and hands it to the pane that takes
 * the page's place when the window grows.
 */
@Composable
internal fun rememberLyricsOpen(inPane: Boolean): MutableState<Boolean> {
    if (inPane) return NowPlayingPane.lyricsOpen
    val open = rememberSaveable { mutableStateOf(NowPlayingPane.lyrics && !CustomizeMode.open) }
    val shown = open.value
    SideEffect { NowPlayingPane.lyricsOpen.value = shown }
    return open
}

/** Enlarges the pane to the whole window, or makes it a pane again. */
@Composable
internal fun ResizeButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val enlarged = NowPlayingPane.enlarged
    Icon(
        imageVector = if (enlarged) VideoIcons.exitFullscreen else VideoIcons.enterFullscreen,
        contentDescription = Lang.t(if (enlarged) "Exit full screen" else "Full screen"),
        tint = Color.White,
        modifier = modifier
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) { NowPlayingPane.resize(context) }
            .padding(2.dp)
            .size(20.dp),
    )
}

/** The title, the seek bar and the buttons of Now Playing in a wide window. */
@Composable
internal fun WideControls(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = ControlsWidth), horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

/** Keeps the last row of Now Playing off the gesture handle in a wide window, and off the edge of the pane. */
@Composable
internal fun Modifier.aboveGestureHandle(): Modifier =
    windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)).padding(bottom = 6.dp)

/**
 * Lifts the last row of Now Playing on a phone off the gesture handle, which a long device name would
 * touch. Only the row moves, into the space above it; the page keeps its layout.
 */
@Composable
internal fun Modifier.offGestureHandle(): Modifier {
    val density = LocalDensity.current
    val handle = WindowInsets.navigationBars.getBottom(density) - WindowInsets.tappableElement.getBottom(density)
    return if (handle > 0) offset { IntOffset(0, -handle / 2) } else this
}

/**
 * Lets a Canvas fill a page of about its own shape. On a wider page it stands in the middle at its
 * own shape. In between, its width follows the page's, so the picture does not jump while the pane
 * grows to the whole window.
 */
internal fun Modifier.canvasInWideWindow(): Modifier = layout { measurable, constraints ->
    val across = canvasWidth(constraints.maxWidth, constraints.maxHeight)
    val picture = measurable.measure(Constraints.fixed(across, constraints.maxHeight))
    layout(constraints.maxWidth, constraints.maxHeight) { picture.place((constraints.maxWidth - across) / 2, 0) }
}

/** How wide a Canvas is shown on a page of [width] by [height]. */
internal fun canvasWidth(width: Int, height: Int): Int {
    val shape = width.toFloat() / height.coerceAtLeast(1)
    if (shape <= FILLED_SHAPE) return width
    val shown = lerp(FILLED_SHAPE, CANVAS_SHAPE, ((shape - FILLED_SHAPE) / (1f - FILLED_SHAPE)).coerceAtMost(1f))
    return (height * shown).roundToInt()
}
