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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.launch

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
    val PlaylistAdd: ImageVector by lazy {
        icon("playlist_add", "M14 10H2v2h12v-2zm0-4H2v2h12V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM2 16h8v-2H2v2z")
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
    view.performHapticFeedback(constant)
}

/**
 * The heart of the side rail. Liking pops the heart with a spring and sends a ring and sparks
 * outwards; the animation is drawn in the draw phase only, so it costs no recomposition.
 */
@Composable
fun LikeButton(liked: Boolean, accent: Color, label: String, onToggle: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val burst = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(liked) }
    LaunchedEffect(liked) {
        if (liked == previous) return@LaunchedEffect
        previous = liked
        if (liked) {
            launch {
                burst.snapTo(0f)
                burst.animateTo(1f, tween(620, easing = FastOutSlowInEasing))
            }
            scale.snapTo(0.6f)
            scale.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = 520f))
        } else {
            scale.snapTo(0.8f)
            scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 700f))
        }
    }
    RailButton(label = label, onClick = onToggle, toggled = liked) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(46.dp).drawBehind {
                val t = burst.value
                if (t >= 1f) return@drawBehind
                val r = size.minDimension / 2f
                val eased = 1f - (1f - t) * (1f - t)
                drawCircle(accent.copy(alpha = (1f - t) * 0.9f), radius = r * (0.45f + 0.65f * eased), style = Stroke(width = 5.dp.toPx() * (1f - t)))
                for (i in 0 until 8) {
                    val angle = (i * 45f + 20f) * (PI / 180f).toFloat()
                    val d = r * (0.6f + 0.75f * eased)
                    val color = if (i % 2 == 0) accent else Color.White
                    drawCircle(
                        color.copy(alpha = 1f - t),
                        radius = 3.2.dp.toPx() * (1f - t * 0.7f),
                        center = Offset(center.x + cos(angle) * d, center.y + sin(angle) * d),
                    )
                }
            },
        ) {
            Icon(
                if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                contentDescription = null,
                tint = if (liked) accent else Color.White,
                modifier = Modifier.size(34.dp).graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                },
            )
        }
    }
}

/** One button of the side rail: an icon over a short label, with instant press feedback. */
@Composable
fun RailButton(label: String, onClick: () -> Unit, toggled: Boolean? = null, icon: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.86f else 1f, spring(dampingRatio = 0.6f, stiffness = 1400f), label = "press")
    val base = Modifier.graphicsLayer {
        scaleX = press
        scaleY = press
    }
    val clickable = if (toggled != null) {
        Modifier.toggleable(value = toggled, interactionSource = interaction, indication = null, role = Role.Switch) { onClick() }
    } else {
        Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
    }
    androidx.compose.foundation.layout.Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = base.then(clickable).padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        icon()
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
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
    val animating = playing && com.music.spotui.ui.components.rememberAnimationsActive()
    val phaseState = if (animating) {
        rememberInfiniteTransition(label = "eq").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "eqPhase",
        )
    } else null
    Canvas(modifier.size(16.dp).graphicsLayer()) {
        val barW = size.width / 5f
        val phase = phaseState?.value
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

/** A round backdrop for an icon on the rail. */
@Composable
fun RailCircle(content: @Composable () -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(46.dp).clip(CircleShape).background(Color(0x26FFFFFF))) { content() }
}
