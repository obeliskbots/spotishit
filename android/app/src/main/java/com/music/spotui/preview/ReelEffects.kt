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
package com.music.spotui.preview

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.turn
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Small icons the feed needs beyond the core icon set, from Material Design path data. */
object ReelIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(com.music.spotui.ui.components.svgPathNodes(path), fill = SolidColor(Color.White))
            .build()

    val Explore: ImageVector by lazy {
        icon(
            "explore",
            "M12 10.9c-.61 0-1.1.49-1.1 1.1s.49 1.1 1.1 1.1c.61 0 1.1-.49 1.1-1.1s-.49-1.1-1.1-1.1zM12 2C6.48 2 2 6.48 2 12s4.48 " +
                "10 10 10 10-4.48 10-10S17.52 2 12 2zm2.19 12.19L6 18l3.81-8.19L18 6l-3.81 8.19z",
        )
    }
    val Pause: ImageVector by lazy { icon("pause", "M6 19h4V5H6v14zm8-14v14h4V5h-4z") }
    val ThumbDown: ImageVector by lazy {
        icon(
            "thumb_down",
            "M15 3H6c-.83 0-1.54.5-1.84 1.22l-3.02 7.05c-.09.23-.14.47-.14.73v2c0 1.1.9 2 2 2h6.31l-.95 4.57-.03.32c0 " +
                ".41.17.79.44 1.06L9.83 23l6.59-6.59c.36-.36.58-.86.58-1.41V5c0-1.1-.9-2-2-2zm4 0v12h4V3h-4z",
        )
    }
    val More: ImageVector by lazy {
        icon(
            "more",
            "M12 7.2a1.6 1.6 0 1 0 0-3.2a1.6 1.6 0 1 0 0 3.2zm0 6.4a1.6 1.6 0 1 0 0-3.2a1.6 1.6 0 1 0 0 3.2zm0 6.4a1.6 1.6 0 1 0 0-3.2a1.6 1.6 0 1 0 0 3.2z",
        )
    }
    val Sound: ImageVector by lazy {
        icon(
            "sound",
            "M16 7.97v8.05c1.48-.73 2.5-2.25 2.5-4.02 0-1.77-1.02-3.29-2.5-4.03zM5 9v6h4l5 5V4L9 9H5zm7-.17v6.34L9.83 13H7v-2h2.83L12 8.83z",
        )
    }
    val Muted: ImageVector by lazy {
        icon(
            "muted",
            "M4.34 2.93L2.93 4.34 7.29 8.7 7 9H3v6h4l5 5v-6.59l4.18 4.18c-.65.49-1.38.88-2.18 1.11v2.06c1.34-.3 2.57-.92 3.61-1.75" +
                "l2.05 2.05 1.41-1.41L4.34 2.93zM10 15.17L7.83 13H5v-2h2.83l.88-.88L10 11.41v3.76zM19 12c0 .82-.15 1.61-.41 2.34l1.53 1.53" +
                "c.56-1.17.88-2.48.88-3.87 0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zm-7-8l-1.88 1.88L12 7.76zm4.5 8" +
                "c0-1.77-1.02-3.29-2.5-4.03v1.79l2.48 2.48c.01-.08.02-.16.02-.24z",
        )
    }
    val Hand: ImageVector by lazy {
        icon(
            "hand",
            "M18.84 15.87l-4.54-2.26c-.17-.07-.35-.11-.54-.11H13v-6c0-.83-.67-1.5-1.5-1.5S10 6.67 10 7.5v10.74l-3.43-.72c-.08-.01-.15-.03-.24-.03" +
                "-.31 0-.59.13-.79.33l-.79.8 4.94 4.94c.27.27.65.44 1.06.44h6.79c.75 0 1.33-.55 1.44-1.28l.75-5.27c.01-.07.02-.14.02-.2" +
                " 0-.62-.38-1.16-.91-1.38z",
        )
    }
}

/** A short vibration: [strong] for a like made by double tap or a reached goal, else a light tick. */
fun reelHaptic(view: View, strong: Boolean) {
    val constant = when {
        strong && Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
        strong -> HapticFeedbackConstants.LONG_PRESS
        Build.VERSION.SDK_INT >= 27 -> HapticFeedbackConstants.KEYBOARD_TAP
        else -> HapticFeedbackConstants.VIRTUAL_KEY
    }
    view.haptic(constant)
}

/** A heart that pops up where the listener double-tapped. */
class HeartBurst(val id: Long, val x: Float, val y: Float, val tilt: Float) {
    val progress = Animatable(0f)
}

/** Draws the [bursts] and removes each one when its animation ends. */
@Composable
fun HeartBursts(bursts: SnapshotStateList<HeartBurst>, accent: Color) {
    Box(Modifier.fillMaxSize()) {
        for (burst in bursts) {
            key(burst.id) {
                LaunchedEffect(burst.id) {
                    burst.progress.animateTo(1f, tween(950, easing = LinearEasing))
                    bursts.remove(burst)
                }
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(120.dp).graphicsLayer {
                        val t = burst.progress.value
                        val s = when {
                            t < 0.16f -> 0.3f + (1.3f - 0.3f) * (t / 0.16f)
                            t < 0.3f -> 1.3f - 0.3f * ((t - 0.16f) / 0.14f)
                            else -> 1f + (t - 0.3f) * 0.3f
                        }
                        scaleX = s
                        scaleY = s
                        rotationZ = burst.tilt * (1f - t * 0.5f)
                        translationX = burst.x - size.width / 2f
                        translationY = burst.y - size.height / 2f - if (t > 0.45f) (t - 0.45f) / 0.55f * 220f else 0f
                        alpha = if (t < 0.6f) 1f else 1f - (t - 0.6f) / 0.4f
                    },
                )
            }
        }
    }
}

/** A ring that fills as the current goal advances, with the count inside. */
@Composable
fun GoalRing(progress: Int, target: Int, accent: Color, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(
        (progress.toFloat() / target.coerceAtLeast(1)).coerceIn(0f, 1f),
        spring(dampingRatio = 0.7f, stiffness = 220f),
        label = "goal",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(34.dp).drawBehind {
            val stroke = 3.5.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(Color(0x40FFFFFF), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(accent, -90f, 360f * fraction, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        },
    ) {
        Text("$progress", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Confetti for a reached goal: about a hundred pieces drawn in one canvas, gone after [durationMs]. */
@Composable
fun Confetti(seed: Int, accent: Color, durationMs: Int = 2600, onDone: () -> Unit) {
    val time = remember(seed) { Animatable(0f) }
    LaunchedEffect(seed) {
        time.animateTo(1f, tween(durationMs, easing = LinearEasing))
        onDone()
    }
    val pieces = remember(seed) {
        val random = Random(seed)
        val palette = listOf(accent, Color.White, Color(0xFFFFC857), Color(0xFFFF6B9A), Color(0xFF6BE4FF), Color(0xFF9BFF8A))
        List(110) {
            ConfettiPiece(
                x = random.nextFloat(),
                vx = (random.nextFloat() - 0.5f) * 0.5f,
                vy = 0.15f + random.nextFloat() * 0.35f,
                delay = random.nextFloat() * 0.25f,
                spin = (random.nextFloat() - 0.5f) * 1400f,
                w = 4f + random.nextFloat() * 4f,
                h = 7f + random.nextFloat() * 6f,
                color = palette[random.nextInt(palette.size)],
                round = random.nextInt(4) == 0,
            )
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = time.value
        for (p in pieces) {
            val local = ((t - p.delay) / (1f - p.delay)).coerceIn(0f, 1f)
            if (local <= 0f) continue
            val x = (p.x + p.vx * local) * size.width
            val y = (-0.08f + p.vy * local + 1.05f * local * local) * size.height
            val alpha = if (local > 0.8f) (1f - local) / 0.2f else 1f
            val w = p.w * density
            val h = p.h * density
            rotate(p.spin * local, Offset(x, y)) {
                if (p.round) {
                    drawCircle(p.color.copy(alpha = alpha), radius = w / 2f, center = Offset(x, y))
                } else {
                    drawRect(p.color.copy(alpha = alpha), Offset(x - w / 2f, y - h / 2f), Size(w, h))
                }
            }
        }
    }
}

private class ConfettiPiece(
    val x: Float,
    val vx: Float,
    val vy: Float,
    val delay: Float,
    val spin: Float,
    val w: Float,
    val h: Float,
    val color: Color,
    val round: Boolean,
)

/** Three bars that move while a whole song plays, and rest when it is paused. */
@Composable
fun EqualizerBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val clock = rememberStepClock(playing)
    Canvas(modifier.size(16.dp).redrawnAlone()) {
        val barW = size.width / 5f
        val phase = clock?.turn(900)
        for (i in 0 until 3) {
            val wave = if (phase != null) {
                0.35f + 0.65f * ((sin((phase * 2f * PI + i * 1.9).toFloat()) + 1f) / 2f)
            } else if (playing) {
                if (i == 1) 0.85f else if (i == 0) 0.5f else 0.65f
            } else {
                0.3f
            }
            val h = size.height * wave
            drawRoundRect(
                color,
                topLeft = Offset(i * 2f * barW, size.height - h),
                size = Size(barW, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f),
            )
        }
    }
}

/** A pill-shaped label over the feed, such as the reason a song was chosen. */
@Composable
fun ReelPill(text: String, icon: ImageVector? = null, background: Color = Color(0x33FFFFFF), modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clip(RoundedCornerShape(50)).background(background).padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
