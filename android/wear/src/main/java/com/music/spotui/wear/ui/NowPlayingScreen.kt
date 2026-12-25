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
package com.music.spotui.wear.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.music.spotui.wear.NowState
import com.music.spotui.wear.PhoneLink
import com.music.spotui.wear.R
import com.music.spotui.wear.playback.WatchSpeaker
import com.music.spotui.wear.shared.WearProtocol
import kotlin.math.PI
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * The watch's Now Playing page: the cover behind everything, a progress ring along the edge of the
 * screen in the cover's colour, the song, the transport buttons and shortcuts to the queue, like
 * and more. While the watch is the speaker the buttons and the ring follow the watch's own player.
 */
@Composable
fun NowPlayingScreen(onQueue: () -> Unit, onMore: () -> Unit, onOutput: () -> Unit) {
    val context = LocalContext.current
    val now by PhoneLink.now.collectAsState()
    val cover by PhoneLink.cover.collectAsState()
    val reachable by PhoneLink.phoneReachable.collectAsState()
    val speaker by WatchSpeaker.state.collectAsState()
    val tone by animateColorAsState(WearColors.coverTone(now.accent), tween(600), label = "tone")
    val onWatch = now.onWatch && speaker.active
    val playing = if (onWatch) speaker.playing else now.playing
    val loading = if (onWatch) speaker.buffering else now.loading
    val duration = if (onWatch && speaker.durationMs > 0) speaker.durationMs else now.durationMs
    val width = LocalConfiguration.current.screenWidthDp
    // Buttons and gaps shrink on a small watch, so that they stay round and inside the ring.
    val fit = (width / FULL_WIDTH_DP).coerceAtMost(1f)
    val onWatchSong = if (onWatch) now.queue.firstOrNull { it.row == speaker.row } else null
    val title = onWatchSong?.title ?: now.title
    val artist = onWatchSong?.artist ?: now.artist

    Box(Modifier.fillMaxSize().background(WearColors.Black)) {
        // The cover, blurred where the system can blur, under a dark fade so the text reads.
        cover?.let { bitmap ->
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.55f,
                modifier = Modifier.fillMaxSize().let { if (Build.VERSION.SDK_INT >= 31) it.blur(18.dp) else it },
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    0f to tone.copy(alpha = 0.18f),
                    0.55f to Color.Black.copy(alpha = 0.55f),
                    1f to Color.Black.copy(alpha = 0.9f),
                ),
            ),
        )
        ProgressRing(tone, duration, moving = if (onWatch) playing else now.moving, since = if (onWatch) speaker else now) {
            if (onWatch) WatchSpeaker.positionMs() else now.positionNow()
        }
        TimeText()

        if (!now.known) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Message(
                    text = if (reachable) stringResource(R.string.waiting_for_phone) else stringResource(R.string.open_on_phone),
                    icon = WearIcons.Phone,
                    action = stringResource(R.string.try_again),
                    onAction = { PhoneLink.refreshPhone(context) },
                )
            }
            return@Box
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize(),
        ) {
            Spacer(Modifier.height(18.dp * fit))
            SpeakerChip(
                text = when {
                    !reachable && !onWatch -> stringResource(R.string.phone_not_connected)
                    onWatch -> stringResource(R.string.on_this_watch)
                    now.onWatch -> stringResource(R.string.paused_on_watch)
                    else -> stringResource(R.string.on_your_phone)
                },
                onWatch = now.onWatch,
                tone = tone,
                modifier = Modifier.widthIn(max = width.dp * 0.78f),
                onClick = onOutput,
            )
            Spacer(Modifier.height(6.dp * fit))
            Text(
                text = title.ifEmpty { stringResource(R.string.nothing_playing) },
                color = WearColors.Text,
                fontFamily = Montserrat,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp).basicMarquee(iterations = 2),
            )
            Text(
                text = artist,
                color = WearColors.TextDim,
                fontFamily = Montserrat,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp),
            )
            Spacer(Modifier.height(10.dp * fit))
            // The arrows point to the song before and after in every language, so their places stay as well.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp * fit)) {
                    RoundButton(WearIcons.Previous, stringResource(R.string.previous), 42.dp * fit, onClick = { previous(context, onWatch) })
                    Box(contentAlignment = Alignment.Center) {
                        RoundButton(
                            icon = if (playing) WearIcons.Pause else WearIcons.Play,
                            label = if (playing) stringResource(R.string.pause) else stringResource(R.string.play),
                            size = 58.dp * fit,
                            filled = true,
                            accent = tone,
                            onClick = { toggle(context, now, onWatch) },
                        )
                        if (loading) Spinner(64.dp * fit, tone.copy(alpha = 0.8f))
                    }
                    RoundButton(WearIcons.Next, stringResource(R.string.next), 42.dp * fit, onClick = { PhoneLink.command(context, WearProtocol.Command.NEXT) })
                }
            }
            Spacer(Modifier.height(10.dp * fit))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp * fit)) {
                if (now.savable) RoundButton(
                    icon = if (now.liked) WearIcons.HeartFilled else WearIcons.Heart,
                    label = if (now.liked) stringResource(R.string.unlike) else stringResource(R.string.like),
                    size = 34.dp * fit,
                    tint = if (now.liked) WearColors.Green else WearColors.Text,
                    onClick = { PhoneLink.command(context, WearProtocol.Command.LIKE) },
                )
                RoundButton(WearIcons.Queue, stringResource(R.string.queue), 34.dp * fit, onClick = onQueue)
                RoundButton(WearIcons.More, stringResource(R.string.more), 34.dp * fit, onClick = onMore)
            }
        }
    }
}

private fun toggle(context: android.content.Context, now: NowState, onWatch: Boolean) {
    when {
        onWatch -> WatchSpeaker.toggle()
        // The watch was the speaker but its player has stopped (the watch app was closed): it
        // takes the sound again.
        now.onWatch -> WatchSpeaker.begin(context)
        else -> PhoneLink.command(context, WearProtocol.Command.TOGGLE)
    }
}

private fun previous(context: android.content.Context, onWatch: Boolean) {
    val player = WatchSpeaker.player()
    if (onWatch && player != null && player.currentPosition > 3_000L) {
        WatchSpeaker.seekTo(0L)
    } else {
        PhoneLink.command(context, WearProtocol.Command.PREVIOUS)
    }
}

/** Which device plays the sound; a tap opens the output choice. */
@Composable
private fun SpeakerChip(text: String, onWatch: Boolean, tone: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (onWatch) tone.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        WearIcon(if (onWatch) WearIcons.Watch else WearIcons.Phone, if (onWatch) tone else WearColors.TextDim, 12.dp)
        Spacer(Modifier.width(4.dp))
        Text(text, color = if (onWatch) tone else WearColors.TextDim, fontFamily = Montserrat, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The song's progress as an arc along the round screen's edge. While [moving] it goes on by one pixel
 * at a time and is drawn without the rest of the page; [since] is the report [position] counts from.
 */
@Composable
private fun ProgressRing(tone: Color, durationMs: Long, moving: Boolean, since: Any, position: () -> Long) {
    fun share() = if (durationMs > 0) (position().toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val progress = remember { Animatable(share()) }
    val pixels = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() } * PI.toFloat()
    WhileInFront(since, durationMs, moving) {
        if (abs(share() - progress.value) * pixels > RING_JUMP_PX) progress.animateTo(share(), tween(250))
        progress.snapTo(share())
        while (moving && progress.value < 1f) {
            delay((durationMs / pixels).toLong().coerceAtLeast(MOTION_STEP_MS))
            progress.snapTo(share())
        }
    }
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val stroke = 5.dp.toPx()
        val inset = stroke / 2 + 2.dp.toPx()
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        drawArc(
            color = Color.White.copy(alpha = 0.12f),
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(stroke),
        )
        if (progress.value > 0f) {
            drawArc(
                color = tone,
                startAngle = -90f,
                sweepAngle = 360f * progress.value,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
    }
}

/** The width of the screen for which the page is laid out. */
private const val FULL_WIDTH_DP = 225f

/** A change of the progress larger than this many pixels is a seek or another song, to which the ring glides. */
private const val RING_JUMP_PX = 4f
