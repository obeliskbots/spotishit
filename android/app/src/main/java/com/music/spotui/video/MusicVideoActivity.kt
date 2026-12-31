/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The full-screen player (landscape, letterboxed on black, system bars hidden, a tap that shows
 * the title, the corner controls, the transport and the scrubber over a shade, hidden again after
 * three and a half seconds of no touches while playing) follows BitChord's FullscreenVideoPlayer
 * (sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MusicVideoLayout.kt, commit
 * 84e796cd9145d7e4f3ded092b40fcdda0d31b5b2), GPL-3.0, by Kushagra Singh and contributors.
 */

package com.music.spotui.video

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.screens.MusicVideoSurface
import com.music.spotui.ui.screens.VideoCornerControls
import com.music.spotui.ui.screens.VideoQualityDialog

/**
 * The music video on the whole screen, in landscape. It shows the same picture as Now Playing
 * (the shared [MusicVideoEngine]) and closes when video mode ends or the listener leaves it.
 */
class MusicVideoActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContent { FullscreenVideo(onExit = { finish() }) }
    }

    companion object {
        /** Opens the full-screen player for the video that plays now. */
        fun open(context: Context) {
            if (MusicVideoMode.active?.showsPicture != true) return
            context.startActivity(
                Intent(context, MusicVideoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK.takeIf { context !is android.app.Activity } ?: 0),
            )
        }
    }
}

/** Shows the controls for this long after the last touch while the video plays. */
private const val CONTROLS_HIDE_MS = 3_500L

@Composable
private fun FullscreenVideo(onExit: () -> Unit) {
    val active = MusicVideoMode.active
    LaunchedEffect(active?.showsPicture, active?.query) {
        if (active?.showsPicture != true) onExit()
    }
    if (active == null || !active.showsPicture) return
    val latestActive by rememberUpdatedState(active)
    var controls by remember { mutableStateOf(true) }
    var touchedAt by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var choosing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            val clock = SongPlayer.musicVideoClock()
            position = clock?.currentPosition ?: 0L
            duration = clock?.duration?.takeIf { it > 0L } ?: latestActive.videoDurationMs
            playing = clock?.isPlaying == true
            if (controls && playing && !dragging && !choosing && SystemClock.uptimeMillis() - touchedAt > CONTROLS_HIDE_MS) controls = false
            com.music.spotui.ui.components.visibleDelay(250L)
        }
    }
    fun touched() {
        touchedAt = SystemClock.uptimeMillis()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                controls = !controls
                touched()
            },
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val aspect = MusicVideoEngine.aspect.coerceAtLeast(0.1f)
            val fitsWidth = maxWidth.value / maxHeight.value.coerceAtLeast(1f) < aspect
            val width = if (fitsWidth) maxWidth else maxHeight * aspect
            val height = if (fitsWidth) maxWidth / aspect else maxHeight
            MusicVideoSurface(MusicVideoEngine.PRIORITY_FULLSCREEN, Modifier.size(width, height))
        }
        AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent, Color.Black.copy(alpha = 0.7f)))),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 28.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(Lang.name(active.title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Lang.name(active.artist), color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(16.dp))
                    VideoCornerControls(
                        active = active,
                        fullscreen = true,
                        onQuality = {
                            choosing = true
                            touched()
                        },
                        onFullscreen = onExit,
                    )
                }
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    TransportButton(VideoIcons.previous, Lang.t("Previous"), 30) {
                        mediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                        touched()
                    }
                    TransportButton(if (playing) VideoIcons.pause else VideoIcons.play, if (playing) Lang.t("Pause") else Lang.t("Play"), 40, large = true) {
                        SongPlayer.togglePlayback()
                        touched()
                    }
                    TransportButton(VideoIcons.next, Lang.t("Next"), 30) {
                        mediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
                        touched()
                    }
                }
                Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(horizontal = 28.dp, vertical = 12.dp)) {
                    val shown = if (dragging) dragValue else if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                    Slider(
                        value = shown,
                        onValueChange = {
                            dragging = true
                            dragValue = it
                            touched()
                        },
                        onValueChangeFinished = {
                            if (duration > 0L) SongPlayer.seekTo((dragValue * duration).toLong())
                            dragging = false
                            touched()
                        },
                        modifier = Modifier.semantics { contentDescription = Lang.t("Seek bar") },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                        ),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(clockText(if (dragging) (dragValue * duration).toLong() else position), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text(clockText(duration), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (choosing) VideoQualityDialog(active) { choosing = false }
}

@Composable
private fun TransportButton(icon: ImageVector, label: String, size: Int, large: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size((size + if (large) 28 else 20).dp)
            .clip(CircleShape)
            .background(if (large) Color.White.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(size.dp))
    }
}

/** Sends a media key to the active media session, which is the app's own while it plays. */
private fun mediaKey(context: Context, code: Int) {
    val audio = context.getSystemService(AudioManager::class.java) ?: return
    audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
    audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
}

private fun clockText(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L)
    return "%d:%02d".format(total / 60, total % 60)
}
