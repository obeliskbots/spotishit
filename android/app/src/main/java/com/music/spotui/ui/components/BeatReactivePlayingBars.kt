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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.music.spotui.audio.PlaybackVisualizer
import com.music.spotui.audio.SpotifyBeatTimeline
import com.music.spotui.audio.SpotifyBeatTimelineRepository
import com.music.spotui.audio.TimelineVisualizerFrame
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.PlayingBars
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroRed
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.isActive

/** A visualizer frame is considered live for this long after it was captured. */
private const val NATIVE_FRAME_FRESH_NANOS = 180_000_000L

/** Without a live visualizer frame for this long, the song's beat timeline is used instead. */
private const val SOUND_MISSING_NANOS = 2_000_000_000L

/** Bar heights shown while a current track is paused. */
private val RestingLevels = floatArrayOf(0.1f, 0.22f, 0.13f, 0.19f, 0.09f)

/** One pass of the wave the bars run while the current track is still starting. */
private const val STARTING_WAVE_MS = 900f

/**
 * Bar heights at [elapsedMs] while the current track is starting: a low wave that travels from
 * the first bar to the last, so the tapped row moves before the first audio arrives.
 */
internal fun startingBarLevels(elapsedMs: Long): FloatArray = FloatArray(5) { band ->
    val phase = (elapsedMs / STARTING_WAVE_MS - band * 0.16f) * 2f * Math.PI.toFloat()
    val wave = 0.5f + 0.5f * sin(phase)
    0.12f + 0.5f * wave * wave
}

/**
 * A track title with a five-bar indicator in front of it.
 *
 * While [isCurrent] is true the indicator is shown and the title uses
 * [playingColor]; otherwise only the title is shown in [inactiveColor]. The
 * indicator uses live playback measurements when they are fresh, the
 * provider beat timeline when there are none, and a deterministic synthetic
 * pattern until that is loaded. The title is a single line by default; a [maxLines]
 * value of zero selects that default, matching the shipped call convention.
 */
@Composable
fun BeatReactiveTrackTitle(
    text: String,
    songId: Int,
    subtitle: String?,
    isCurrent: Boolean,
    isPlaying: Boolean,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight?,
    modifier: Modifier = Modifier,
    playingColor: Color = Color.Unspecified,
    maxLines: Int = 1,
) {
    val activeColor = if (playingColor == Color.Unspecified) ZiroRed else playingColor
    // Hardly any row of a list is ever the current one, so the indicator and its motion are built
    // when the title first becomes current and are kept from then on.
    val startsCurrent = remember { isCurrent }
    val used = remember { booleanArrayOf(false) }
    if (isCurrent) used[0] = true
    val shownColor = if (isCurrent) activeColor else color
    if (!used[0]) {
        TitleText(text, modifier.fillMaxWidth(), shownColor, fontSize, fontWeight, maxLines)
        return
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visibleState = remember { MutableTransitionState(startsCurrent) }.apply { targetState = isCurrent },
            enter = fadeIn(tween(180)) +
                expandHorizontally(tween(220), expandFrom = Alignment.Start),
            exit = fadeOut(tween(120)) +
                shrinkHorizontally(tween(170), shrinkTowards = Alignment.Start),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BeatReactivePlayingBars(
                    songId = songId,
                    spotifyTrackId = subtitle.orEmpty(),
                    isPlaying = isPlaying,
                    color = activeColor,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
        }
        TitleText(text, Modifier.weight(1f), shownColor, fontSize, fontWeight, maxLines)
    }
}

@Composable
private fun TitleText(text: String, modifier: Modifier, color: Color, fontSize: TextUnit, fontWeight: FontWeight?, maxLines: Int) {
    Text(
        text = Lang.name(text),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        overflow = TextOverflow.Ellipsis,
        softWrap = false,
        minLines = 1,
        maxLines = if (maxLines == 0) 1 else maxLines,
    )
}

/**
 * Five vertical bars that follow the current playback: live analyzer frames
 * first, then a provider beat timeline, then a synthetic pattern. The bars
 * rest at [RestingLevels] while playback is paused.
 */
@Composable
fun BeatReactivePlayingBars(
    songId: Int,
    spotifyTrackId: String = "",
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = ZiroRed,
) {
    val displayLevels = remember(songId) { mutableStateOf(RestingLevels.copyOf()) }
    val displayBeat = remember(songId) { mutableFloatStateOf(0f) }
    val context = LocalContext.current.applicationContext
    val beatTimeline: MutableState<SpotifyBeatTimeline?> =
        remember(spotifyTrackId) { mutableStateOf(SpotifyBeatTimelineRepository.cached(spotifyTrackId)) }

    // The beat timeline is asked for only when the sound itself cannot be followed, for example
    // while the song plays on another device.
    var soundMissing by remember(songId) { mutableStateOf(false) }

    LaunchedEffect(spotifyTrackId, soundMissing) {
        if (soundMissing && beatTimeline.value == null) {
            beatTimeline.value = SpotifyBeatTimelineRepository.get(context, spotifyTrackId)
        }
    }

    // While the current track is still starting, the bars run a low wave in place of resting.
    val starting = !isPlaying && com.music.spotui.di.CurrentSongState.shared?.preparingState?.value == true

    LaunchedEffect(songId, spotifyTrackId, isPlaying, beatTimeline.value, starting) {
        if (!isPlaying) {
            displayBeat.floatValue = 0f
            if (starting) {
                val start = System.nanoTime()
                while (isActive) {
                    if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) {
                        awaitVisible()
                        continue
                    }
                    awaitDecorStep { displayLevels.value = startingBarLevels((System.nanoTime() - start) / 1_000_000) }
                }
            }
            displayLevels.value = RestingLevels.copyOf()
            return@LaunchedEffect
        }

        var previousFrameNanos = 0L
        var lastLiveNanos = 0L
        var clockAnchorNanos = System.nanoTime()
        var clockAnchorPositionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
        var lastRawPositionMs = clockAnchorPositionMs
        val fallbackSeed = if (spotifyTrackId.length == 22) spotifyTrackId.hashCode() else songId

        while (isActive) {
            if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) {
                previousFrameNanos = 0L
                awaitVisible()
                continue
            }
            // About 30 updates a second are enough for the bars, and they share those with whatever
            // else moves on the screen.
            awaitDecorStep { frameNanos ->
                val deltaSeconds = if (previousFrameNanos == 0L) {
                    1f / 60f
                } else {
                    ((frameNanos - previousFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                previousFrameNanos = frameNanos

                val liveFrame = PlayingBars.frame(frameNanos) ?: PlaybackVisualizer.INSTANCE.frames.value
                val capturedAgo = frameNanos - liveFrame.capturedAtNanos
                val live = liveFrame.capturedAtNanos >= clockAnchorNanos &&
                    capturedAgo in 0 until NATIVE_FRAME_FRESH_NANOS
                if (live || lastLiveNanos == 0L) lastLiveNanos = frameNanos
                soundMissing = frameNanos - lastLiveNanos > SOUND_MISSING_NANOS

                val rawPositionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
                var anchoredPositionMs = clockAnchorPositionMs +
                    (frameNanos - clockAnchorNanos).coerceAtLeast(0L) / 1_000_000
                if (rawPositionMs != lastRawPositionMs || abs(rawPositionMs - anchoredPositionMs) > 500) {
                    clockAnchorPositionMs = rawPositionMs
                    clockAnchorNanos = frameNanos
                    lastRawPositionMs = rawPositionMs
                }
                anchoredPositionMs = clockAnchorPositionMs +
                    (frameNanos - clockAnchorNanos).coerceAtLeast(0L) / 1_000_000

                val timeline = beatTimeline.value
                val durationMs = timeline?.durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE
                val positionMs = anchoredPositionMs.coerceAtMost(durationMs)
                val timelineFrame: TimelineVisualizerFrame? = timeline?.frameAt(positionMs)

                val rawLevels = when {
                    live -> FloatArray(5) { liveFrame.level(it) }
                    timelineFrame != null -> timelineFrame.levels
                    else -> syntheticBeatLevels(fallbackSeed, positionMs)
                }
                val rawBeat = when {
                    live -> liveFrame.beat
                    timelineFrame != null -> timelineFrame.beat
                    else -> syntheticBeatPulse(fallbackSeed, positionMs)
                }

                val previousLevels = displayLevels.value
                val smoothed = FloatArray(5)
                for (band in 0 until 5) {
                    val rate = if (rawLevels[band] > previousLevels[band]) 24f else 10f
                    val amount = (1f - exp(-rate * deltaSeconds)).coerceIn(0f, 1f)
                    smoothed[band] = (
                        previousLevels[band] + (rawLevels[band] - previousLevels[band]) * amount
                    ).coerceIn(0f, 1f)
                }
                val beatRate = if (rawBeat > displayBeat.floatValue) 30f else 8f
                val beatAmount = (1f - exp(-beatRate * deltaSeconds)).coerceIn(0f, 1f)
                displayLevels.value = smoothed
                displayBeat.floatValue = (
                    displayBeat.floatValue + (rawBeat - displayBeat.floatValue) * beatAmount
                ).coerceIn(0f, 1f)
            }
        }
    }

    val gradientColors = remember(color) {
        listOf(
            color.copy(alpha = 0.72f),
            color,
            color.copy(alpha = 0.82f),
        )
    }

    Canvas(
        modifier = modifier
            .size(24.dp, 22.dp)
            // The glow around the bars reaches a little past their edges.
            .redrawnAlone(room = 2.dp)
            .semantics {
                contentDescription = if (isPlaying) {
                    "Audio reacting to playback"
                } else {
                    "Current track"
                }
            },
    ) {
        drawPlayingBars(displayLevels, displayBeat.floatValue, color, gradientColors)
    }
}

/** Draws the five rounded bars, including the soft glow around each bar. */
private fun DrawScope.drawPlayingBars(
    displayLevels: MutableState<FloatArray>,
    displayBeat: Float,
    color: Color,
    gradientColors: List<Color>,
) {
    val levels = displayLevels.value
    val gap = 2.dp.toPx()
    val barWidth = (size.width - (levels.size - 1) * gap) / levels.size
    val minHeight = 3.dp.toPx()
    val maxHeight = size.height * 0.92f
    val glow = displayBeat * 0.24f

    levels.forEachIndexed { index, level ->
        val height = minHeight + (maxHeight - minHeight) * level.coerceIn(0f, 1f)
        val left = index * (barWidth + gap)
        val top = (size.height - height) / 2f
        val radius = CornerRadius(barWidth / 2f)

        if (glow > 0.01f) {
            drawRoundRect(
                color = color.copy(alpha = glow),
                topLeft = Offset(left - 1.dp.toPx(), top - 1.5.dp.toPx()),
                size = Size(barWidth + 2.dp.toPx(), height + 3.dp.toPx()),
                cornerRadius = CornerRadius(barWidth),
            )
        }
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = gradientColors,
                startY = top,
                endY = top + height,
            ),
            topLeft = Offset(left, top),
            size = Size(barWidth, height),
            cornerRadius = radius,
        )
    }
}

/** Deterministic five-band pattern used when no analysis is available. */
private fun syntheticBeatLevels(seed: Int, positionMs: Long): FloatArray {
    val seconds = positionMs / 1000.0
    val pulse = syntheticBeatPulse(seed, positionMs)
    val seedMagnitude = abs(seed.toLong())
    val decay = exp(
        ((((seedMagnitude % 57) + 112) * seconds / 60.0) + 0.5).rem(1.0) * -10.5,
    ).toFloat()
    val phase = (seedMagnitude % 997).toDouble()

    return FloatArray(5) { band ->
        val bandValue = band.toDouble()
        val wave = sin(
            ((0.24 * bandValue + 1.35) * seconds +
                phase * 0.013 +
                bandValue * 0.91) * Math.PI,
        ).toFloat() * 0.5f + 0.5f
        val pulseWeight = when (band) {
            0 -> 0.86f
            1 -> 0.65f
            2 -> 0.38f
            3 -> 0.18f
            else -> 0.12f
        }
        val decayWeight = when (band) {
            0 -> 0.1f
            1 -> 0.22f
            2 -> 0.38f
            3 -> 0.58f
            else -> 0.72f
        }
        (wave * 0.28f + 0.08f + pulseWeight * pulse + decayWeight * decay).coerceIn(0f, 1f)
    }
}

/** Deterministic beat pulse used when no analysis is available. */
private fun syntheticBeatPulse(seed: Int, positionMs: Long): Float {
    val beat = (
        (positionMs / 1000.0) * ((abs(seed) % 57) + 112)
        ) / 60.0
    return exp((beat % 1.0) * -10.5).toFloat()
}
