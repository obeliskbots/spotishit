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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.PlaybackVideo
import com.music.spotui.vibes.CustomizeMode
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// When Now Playing shows the Canvas of its song, and what stands in for the video while it has no picture.

/** Time a low-end phone may take to show a Canvas video's first frame before the cover is used. */
private const val LOW_END_CANVAS_FIRST_FRAME_MS = 2_500L

/** Time a standard device may take to show a Canvas video's first frame before the cover is used. */
private const val STANDARD_CANVAS_FIRST_FRAME_MS = 1_000L

/** How long a song that follows one with a Canvas may leave open whether it has one itself. */
private const val CANVAS_LOOKUP_MS = 700L

/** The length of the fade between the large cover and the Canvas; [com.music.spotui.ui.motion.QuickMotion] halves it. */
private const val LOOK_FADE_MS = 360

/** Time full-screen lyrics stay open before the Canvas video under them is stopped. */
private const val CANVAS_PARK_DELAY_MS = 600L

/** Longest time the kept Canvas frame waits for the restarted video before the cover is shown instead. */
private const val CANVAS_HELD_FRAME_MS = 4_000L

/** Wait before a failed copy of the Canvas frame is tried again. */
private const val CANVAS_CAPTURE_RETRY_MS = 250L

/** What Now Playing shows of a Canvas at one moment, and in place of it. */
@Immutable
internal data class CanvasStage(
    val player: ExoPlayer?,
    val hold: CanvasHold,
    /** Set by the view of the video: it is hidden, and no frame can come. */
    val hidden: MutableState<Boolean>,
    /** The frame kept while full-screen lyrics were open, beneath the video until it renders. */
    val kept: ImageBitmap?,
    /** The view of the video is there. */
    val mounted: Boolean,
    /** The page shows the video, or the frame kept of it. */
    val showing: Boolean,
    /** The last picture of the song before is still there, and the backdrop goes over it. */
    val leaving: Boolean,
    /** The page has the look of a Canvas; see [canvasLook]. */
    val look: Boolean,
    /** The large cover is shown. */
    val cover: Boolean,
    /** Whether the large cover of this song has been on screen. */
    val coverSeen: State<Boolean>,
    val coverAlpha: State<Float>,
    /** The backdrop lies over the video until its first frame is there and then fades away. */
    val veil: State<Float>,
    val veiled: Boolean,
)

/** Whether the video of one song started, as far as it is known. */
private class CanvasStart {
    /** True once a frame was shown, false when the cover is shown for good. */
    var shown by mutableStateOf<Boolean?>(null)

    /**
     * Set when a Canvas that has not rendered its first frame has been waited for as long as the
     * first-frame wait while the screen was not resumed (for example under a translucent screen).
     * The cover then stands in until the video renders, without ending the wait for it.
     */
    var overdue by mutableStateOf(false)
}

/** The first moments of one song. */
private class SongOpening {
    /** Whether the song has a Canvas is not known for a while already. */
    var lookupOverdue by mutableStateOf(false)
    val coverSeen = mutableStateOf(false)
}

/** Whether a frame of the Canvas is on screen now. */
private fun CanvasPreload.visible(): Boolean = PlaybackVideo.visible(NowLayout.canvas(url), null)

/**
 * The [CanvasStage] of the song [songId]. [videoOn] and [captioned] say that a music video or the
 * captions of an episode take the place of the cover, and [last] carries the look of the page from
 * song to song; [afterCanvas] is the one the song began with.
 */
@Composable
internal fun rememberCanvasStage(
    canvas: CanvasPreload,
    songId: Int,
    videoOn: Boolean,
    captioned: Boolean,
    lyricsOpen: State<Boolean>,
    resumed: Boolean,
    lowEndDevice: Boolean,
    last: LastLook,
    afterCanvas: Boolean,
): CanvasStage {
    val player = canvas.player
    // The cover and the backdrop are what the Customize editor changes, so they are shown there instead of a Canvas.
    val url = if (videoOn || CustomizeMode.open) null else NowLayout.canvas(canvas.url)
    val visible = PlaybackVideo.visible(url, currentComposer)
    val start = remember(songId, url) { CanvasStart() }
    // A Canvas whose URL is known is about to render its first frame: keep the cover and backdrop
    // hidden briefly so the cover never flashes over the opening video frame.
    // The waits below count only while the screen is resumed, so time with the screen off or
    // another screen in front does not use them up; each resume starts a fresh wait.
    val expected = url != null && start.shown == null && !start.overdue
    val firstFrameMs = if (lowEndDevice) LOW_END_CANVAS_FIRST_FRAME_MS else STANDARD_CANVAS_FIRST_FRAME_MS
    // This wait is the only first-frame deadline for the Canvas. It is held while the screen is
    // not resumed, while full-screen lyrics cover Now Playing and while Settings hides the pane,
    // because the video cannot be seen then.
    val hidden = remember { mutableStateOf(false) }
    val lyricsCover = lyricsOpen.value
    val held = !resumed || lyricsCover || hidden.value
    LaunchedEffect(songId, url, player, held) {
        if (url == null) {
            if (canvas.resolved) start.shown = false
        } else if (start.shown == null && player != null) {
            start.awaitFirstFrame(canvas, player, firstFrameMs, held, lyricsOpen)
        }
    }
    val rendered = start.shown != false && url != null && player != null
    // Full-screen lyrics are opaque and cover the whole of Now Playing. While they are open, the
    // Canvas video is stopped and its view removed, which frees the video decoder, its output
    // buffers and the video layer. The frame on screen is kept as a picture at half size and shown
    // in the video's place when the lyrics close, until the video, which resumes from the same
    // position, renders again. Now Playing keeps its Canvas look throughout.
    val hold = remember(player, url) { CanvasHold() }
    val park = lyricsCover && rendered && start.shown == true
    val parked = park && hold.parked
    // A Canvas that has not yet shown a frame is not mounted while full-screen lyrics cover Now
    // Playing, so no video decoder runs behind them; it is mounted when the lyrics close.
    val mounted = canvasMountedFor(rendered, parked, lyricsCover, start.shown)
    // A Canvas that was showing has no frame on screen: after the lyrics close, after its surface
    // was replaced, or while it is prepared again after the app was hidden. The kept frame stands
    // in for it; without one the cover does, so Now Playing never shows the gradient alone. The
    // stand-in does not depend on the screen's lifecycle, because a paused screen can still be
    // visible. The recovery time below is only counted while the video can be seen (lost).
    val missing = rendered && start.shown == true && !visible && !lyricsCover && !parked
    val lost = missing && resumed && !hidden.value
    val coverStandsIn = missing && hold.frame == null
    val showing = rendered && (visible || (start.shown == true && !coverStandsIn))
    // Whether this song has a Canvas is not known yet; the answer usually takes a moment only.
    val opening = remember(songId) { SongOpening() }
    LaunchedEffect(songId) {
        delay(CANVAS_LOOKUP_MS)
        opening.lookupOverdue = true
    }
    val undecided = afterCanvas && !canvas.resolved && !opening.lookupOverdue && !videoOn && !CustomizeMode.open
    // A cover that is on screen already stays until the video covers it. Hiding it as soon as the
    // Canvas is known would leave the page empty until the first frame.
    // The cover that has just appeared is only looked at where it matters, so the page does not run again for it.
    val look = canvasLook(showing, expected, undecided, coverSeen = (expected || undecided) && opening.coverSeen.value)
    val cover = !look && !captioned
    SideEffect {
        if (cover) opening.coverSeen.value = true
        last.canvas = look
    }
    val coverAlpha = animateFloatAsState(if (cover) 1f else 0f, tween(LOOK_FADE_MS), label = "Cover")
    // The backdrop lies over the video until its first frame is there and then fades away. The
    // blurred cover is a picture below the video, which it simply makes room for.
    val veil = animateFloatAsState(if (showing) 0f else 1f, tween(LOOK_FADE_MS), label = "Canvas")
    val veiled by remember { derivedStateOf { veil.value > 0f } }
    val veilClosed by remember { derivedStateOf { veil.value >= 1f } }
    LaunchedEffect(hold, park) {
        if (park) hold.park(canvas, player) else hold.parked = false
    }
    LaunchedEffect(hold, lost) {
        if (lost) {
            start.awaitReturn(canvas, hold)
        } else if (visible && !lyricsCover) {
            // The video renders again, so the kept frame is no longer needed. A frame kept for the
            // lyrics, or while the screen is not resumed, stays.
            hold.frame = null
        }
    }
    return CanvasStage(
        player = player,
        hold = hold,
        hidden = hidden,
        kept = hold.frame.takeIf { rendered && !lyricsCover },
        mounted = mounted,
        showing = showing,
        leaving = mounted && look && !showing && !veilClosed,
        look = look,
        cover = cover,
        coverSeen = opening.coverSeen,
        coverAlpha = coverAlpha,
        veil = veil,
        veiled = veiled,
    )
}

/**
 * Waits for the first frame of the Canvas in [player]. When none comes within [firstFrameMs], the
 * cover is shown and the Canvas given up. The time does not count while the wait is [held].
 */
private suspend fun CanvasStart.awaitFirstFrame(
    canvas: CanvasPreload,
    player: ExoPlayer,
    firstFrameMs: Long,
    held: Boolean,
    lyricsOpen: State<Boolean>,
) {
    // A video the player cannot open (an unsupported file, a refused address) renders no
    // frame, so the cover is shown as soon as the error is reported rather than after the
    // first-frame wait, during which Now Playing would show neither the video nor the cover.
    if (player.playerError != null) {
        shown = false
        canvas.decline()
        return
    }
    if (held) {
        // Under full-screen lyrics the video is not mounted (see canvasMountedFor), so there is no
        // frame to wait for; the wait starts afresh when the lyrics close.
        if (lyricsOpen.value) return
        // The wait for the first frame is held. While no frame is on screen for as long as
        // that wait, the cover stands in; the video still replaces it once it renders.
        coroutineScope {
            launch {
                canvasErrors(player).first()
                shown = false
                canvas.decline()
            }
            snapshotFlow { canvas.visible() }
                .collectLatest { seen ->
                    if (!seen) {
                        delay(firstFrameMs)
                        overdue = true
                    }
                }
        }
        return
    }
    // Wait for the Canvas surface to render frame 1. Once frame 1 appears, lock Canvas mode
    // so transient decoder buffering never flashes the cover. If it fails to render in time,
    // or the player reports an error first, release CanvasView and its player and fall back
    // cleanly to the cover.
    val appeared = withTimeoutOrNull(firstFrameMs) {
        merge(
            snapshotFlow { canvas.visible() }.filter { it },
            canvasErrors(player).map { false },
        ).first()
    } == true
    val seen = appeared || (player.playerError == null && canvas.visible())
    shown = seen
    if (!seen) canvas.decline()
}

/** Keeps the frame on screen and stops the video of [player], which full-screen lyrics cover. */
private suspend fun CanvasHold.park(canvas: CanvasPreload, player: ExoPlayer) {
    // A quick look at the lyrics keeps the video running.
    delay(CANVAS_PARK_DELAY_MS)
    // A frame still waiting for a restarted video to render stays; it is what was last seen.
    val videoShown = canvas.visible()
    var picture = frame?.takeIf { !videoShown } ?: capture()
    if (picture == null) {
        // A copy can fail while the surface briefly has no buffer; it is tried once more.
        delay(CANVAS_CAPTURE_RETRY_MS)
        picture = capture()
    }
    // The video is parked even without a picture. The cover then stands in for it when the
    // lyrics close, until the video renders again.
    frame = picture
    player.stop()
    parked = true
}

/**
 * The kept frame or the cover stays until the video renders again. If it does not render in time
 * (for example when the video cannot be loaded again), Now Playing falls back to the cover,
 * as it does when a Canvas fails to start.
 */
private suspend fun CanvasStart.awaitReturn(canvas: CanvasPreload, hold: CanvasHold) {
    val back = withTimeoutOrNull(CANVAS_HELD_FRAME_MS) { snapshotFlow { canvas.visible() }.first { it } } == true
    if (back) return
    shown = false
    hold.frame = null
    canvas.decline()
}
