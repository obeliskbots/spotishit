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
 * The layout (the video across the player's width at its own shape, a black backdrop with a
 * spinner until the first frame, a fade in, a quality box and a full-screen button in the top
 * corner, and a quality list of Auto and the offered heights) follows BitChord
 * (sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MusicVideoLayout.kt and
 * app/src/main/java/com/music/bitchord/ui/player/MusicVideoPlayer.kt, commit
 * 84e796cd9145d7e4f3ded092b40fcdda0d31b5b2), GPL-3.0, by Kushagra Singh and contributors.
 */

package com.music.spotui.ui.screens

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.choice
import com.music.spotui.video.MusicVideoActivity
import com.music.spotui.video.MusicVideoEngine
import com.music.spotui.video.MusicVideoMode
import com.music.spotui.video.VideoIcons
import com.music.spotui.video.rememberHeldPicture

/** The shortest and widest picture shapes laid out as they are; others are held to these. */
private const val MIN_ASPECT = 1f
private const val MAX_ASPECT = 2.4f

/**
 * The music video on Now Playing: across the player's width at the picture's own shape, black
 * with a spinner until the first frame, then the picture fading in, with the quality box and the
 * full-screen button in the top corner.
 */
@Composable
internal fun MusicVideoStage(active: MusicVideoMode.Active, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val aspect = MusicVideoEngine.aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
    var choosing by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(LookUi.round(10f))
            .background(Color.Black),
    ) {
        MusicVideoSurface(MusicVideoEngine.PRIORITY_NOW_PLAYING, Modifier.fillMaxSize())
        VideoCornerControls(
            active = active,
            fullscreen = false,
            onQuality = { choosing = true },
            onFullscreen = { MusicVideoActivity.open(context) },
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        )
    }
    if (choosing) VideoQualityDialog(active) { choosing = false }
}

/** A place that shows the picture of [MusicVideoEngine]. */
private class VideoPlace {
    private var view by mutableStateOf<View?>(null)

    /** Whether the engine has drawn a frame here. */
    val shown: Boolean get() = view != null && MusicVideoEngine.shownView === view

    /** Asks the engine to draw on [target]; the place with the highest [priority] gets the picture. */
    fun <V : View> claim(target: V, priority: Int): V {
        view = target
        MusicVideoEngine.claim(target.context, this, target, priority)
        return target
    }

    fun release() = MusicVideoEngine.release(this)

    /** How far the picture has faded in; a [held] picture stands in for the video. */
    @Composable
    fun fade(held: Boolean = false): State<Float> = animateFloatAsState(if (shown || held) 1f else 0f, tween(320), label = "videoFade")

    /** The picture to draw here until the player has drawn on the surface given back with the app, or null. */
    @Composable
    fun heldPicture(): ImageBitmap? = rememberHeldPicture(view as? SurfaceView, shown, MusicVideoEngine.turn)
}

/**
 * The picture claimed at [priority], filling the area as laid out by the caller. Black with a
 * spinner until the first frame is drawn here.
 *
 * The picture has a surface below the app's window. The system shows the decoder's frames on it,
 * so they are neither copied to the app's graphics memory nor drawn into its window. The surface
 * has no transparency: the picture appears as the black above it fades out. When the app comes
 * back into view, the last picture covers the new surface until the player has drawn on it.
 */
@Composable
internal fun MusicVideoSurface(priority: Int, modifier: Modifier = Modifier) {
    val place = remember { VideoPlace() }
    val held = place.heldPicture()
    val fade by place.fade(held != null)
    Box(modifier = modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx -> place.claim(SurfaceView(ctx), priority) },
            modifier = Modifier.fillMaxSize(),
            onRelease = { place.release() },
        )
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 1f - fade) })
        if (held != null) {
            Image(held, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        } else if (!place.shown) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
        }
    }
}

/**
 * The picture over the mini player's cover: it fills the area, its edges are cut, and it is clear
 * until the first frame is drawn here. It is drawn into the app's window, so that it can fade in
 * over the cover.
 */
@Composable
internal fun MiniMusicVideo(modifier: Modifier = Modifier) {
    val place = remember { VideoPlace() }
    val fade by place.fade()
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val aspect = MusicVideoEngine.aspect.coerceAtLeast(0.1f)
        val boxAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1f
        AndroidView(
            factory = { ctx -> place.claim(TextureView(ctx), MusicVideoEngine.PRIORITY_MINI) },
            modifier = Modifier
                .then(
                    if (aspect > boxAspect) Modifier.requiredSize(width = maxHeight * aspect, height = maxHeight)
                    else Modifier.requiredSize(width = maxWidth, height = maxWidth / aspect),
                )
                .graphicsLayer { alpha = fade },
            onRelease = { place.release() },
        )
    }
}

/** The quality box and the full-screen button over a corner of the picture. */
@Composable
internal fun VideoCornerControls(
    active: MusicVideoMode.Active,
    fullscreen: Boolean,
    onQuality: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (MusicVideoEngine.heights(active).size > 1) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(onClick = onQuality)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = qualityLabel(MusicVideoEngine.activeHeight),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onFullscreen),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (fullscreen) VideoIcons.exitFullscreen else VideoIcons.enterFullscreen,
                contentDescription = if (fullscreen) "Exit full screen" else "Full screen",
                tint = Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/** The quality list: Auto, then every height the video offers. */
@Composable
internal fun VideoQualityDialog(active: MusicVideoMode.Active, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val heights = MusicVideoEngine.heights(active)
    val held = MusicVideoEngine.heldHeight
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF1C1C1E))
                .padding(vertical = 10.dp),
        ) {
            Text(
                "Video quality",
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            QualityRow("Auto (${qualityLabel(MusicVideoEngine.autoHeight(context))})", held <= 0) {
                MusicVideoEngine.setQuality(context, 0)
                onDismiss()
            }
            heights.forEach { height ->
                QualityRow(qualityName(height), held == height) {
                    MusicVideoEngine.setQuality(context, height)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(if (selected) Color(0xFF1ED760) else Color.White.copy(alpha = 0.18f)),
        )
        Spacer(Modifier.width(14.dp))
        Text(label, color = Color.White, fontSize = 15.sp)
    }
}

/** The short label of a picture height, as on the quality box. */
internal fun qualityLabel(height: Int): String = when {
    height <= 0 -> "Auto"
    height <= 480 -> "${height}p"
    height <= 720 -> "HD"
    height <= 1080 -> "Full HD"
    height <= 1440 -> "2K"
    else -> "4K"
}

/** The name of a picture height in the quality list. */
internal fun qualityName(height: Int): String {
    val short = qualityLabel(height)
    return if (short.endsWith("p")) short else "${height}p · $short"
}

/** Whether the mini player and Now Playing should show the picture of [active] for [trackId]. */
internal fun showsVideoFor(active: MusicVideoMode.Active?, trackId: String, request: String): Boolean =
    active != null && trackId.isNotBlank() && active.trackId == trackId && active.showsPicture && active.query == request
