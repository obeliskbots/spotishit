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

import android.Manifest
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.music.spotui.wear.PhoneLink
import com.music.spotui.wear.R
import com.music.spotui.wear.recognize.Recognized
import com.music.spotui.wear.recognize.Recognizer
import com.music.spotui.wear.shared.WearProtocol
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What the recognition page shows. */
private sealed interface Phase {
    data object Idle : Phase
    data class Busy(val searching: Boolean) : Phase
    data class Found(val song: Recognized) : Phase
    data class Empty(val text: String) : Phase
}

/**
 * Recognizes the music around the watch: a large microphone button with rings that follow the
 * sound, then the song with a button that plays it on the phone.
 */
@Composable
fun RecognizeScreen(autoStart: Boolean, onPlayed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf<Phase>(Phase.Idle) }
    var level by remember { mutableFloatStateOf(0f) }
    var run by remember { mutableIntStateOf(if (autoStart && Recognizer.hasPermission(context)) 1 else 0) }
    var sending by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) run++ else phase = Phase.Empty(context.getString(R.string.needs_microphone))
    }
    LaunchedEffect(run) {
        if (run == 0) return@LaunchedEffect
        phase = Phase.Busy(searching = false)
        val outcome = Recognizer.recognize(
            context,
            level = { level = it },
            phase = { phase = Phase.Busy(searching = it == "searching") },
        )
        level = 0f
        phase = when (outcome) {
            is Recognizer.Outcome.Match -> Phase.Found(outcome.song)
            Recognizer.Outcome.NoMatch -> Phase.Empty(context.getString(R.string.no_match))
            is Recognizer.Outcome.Failed -> Phase.Empty(outcome.reason)
        }
    }
    fun start() {
        if (Recognizer.hasPermission(context)) run++ else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Box(Modifier.fillMaxSize().background(WearColors.Black), contentAlignment = Alignment.Center) {
        TimeText()
        when (val p = phase) {
            is Phase.Found -> Found(
                song = p.song,
                sending = sending,
                onPlay = {
                    sending = true
                    scope.launch {
                        PhoneLink.request(
                            context,
                            JSONObject()
                                .put("kind", WearProtocol.Request.PLAY_RECOGNIZED)
                                .put("title", p.song.title)
                                .put("artist", p.song.artist)
                                .put("isrc", p.song.isrc),
                        )
                        sending = false
                        onPlayed()
                    }
                },
                onAgain = { start() },
            )
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Listener(
                    busy = p is Phase.Busy,
                    level = { level },
                    onClick = { if (p !is Phase.Busy) start() },
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = when (p) {
                        is Phase.Busy -> if (p.searching) stringResource(R.string.looking_it_up) else stringResource(R.string.listening)
                        is Phase.Empty -> p.text
                        else -> stringResource(R.string.tap_to_find)
                    },
                    color = WearColors.TextDim,
                    fontFamily = Montserrat,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 28.dp),
                )
            }
        }
    }
}

/** The microphone button with rings that grow with the sound while listening. */
@Composable
private fun Listener(busy: Boolean, level: () -> Float, onClick: () -> Unit) {
    val label = stringResource(R.string.whats_this_song)
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp)) {
        if (busy) Rings(level)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(66.dp)
                .clip(CircleShape)
                .background(WearColors.Accent)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
        ) {
            WearIcon(WearIcons.Mic, WearColors.OnAccent, 32.dp)
        }
    }
}

/** Three rings that run outwards, around a disc that grows with the sound. */
@Composable
private fun Rings(level: () -> Float) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val wave by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "wave")
    val loud by animateFloatAsState(level().coerceIn(0f, 1f), tween(90), label = "loud")
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val base = size.minDimension / 2 * 0.55f
        for (i in 0..2) {
            val t = (wave + i / 3f) % 1f
            val radius = base + (size.minDimension / 2 - base) * t
            drawCircle(
                color = WearColors.Accent.copy(alpha = (1f - t) * 0.6f),
                radius = radius,
                style = Stroke(2.dp.toPx()),
            )
        }
        drawCircle(WearColors.Highlight.copy(alpha = 0.35f), radius = base * (1f + loud * 0.45f))
    }
}

/** The recognized song. */
@Composable
private fun Found(song: Recognized, sending: Boolean, onPlay: () -> Unit, onAgain: () -> Unit) {
    val art = remember(song) { song.cover?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
    ) {
        if (art != null) {
            Image(
                bitmap = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            song.title,
            color = WearColors.Text,
            fontFamily = Montserrat,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            song.artist,
            color = WearColors.TextDim,
            fontFamily = Montserrat,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (sending) stringResource(R.string.starting) else stringResource(R.string.play_on_phone), filled = true, onClick = onPlay)
            Pill(stringResource(R.string.again), filled = false, onClick = onAgain)
        }
    }
}

@Composable
private fun Pill(text: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (filled) WearColors.Accent else WearColors.SurfaceHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text,
            color = if (filled) WearColors.OnAccent else WearColors.Text,
            fontFamily = Montserrat,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            maxLines = 1,
        )
    }
}
