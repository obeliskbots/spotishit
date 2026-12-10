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

package com.music.spotui.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.desk.Desk
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Signature red of the Spotishit brand, used for primary buttons and the glow. */
internal val BrandRed = Color(0xFFE22134)

/** Brighter red used at the hot centre of the glow. */
internal val BrandRedHot = Color(0xFFFF3B4E)

/** Deep crimson the glow fades through before reaching the page background. */
internal val BrandCrimson = Color(0xFF7A1428)

/** Near-black page background of the welcome screens. */
internal val BrandNight = Color(0xFF0B0507)

/** Raised surface colour of cards on the welcome screens. */
internal val BrandSurface = Color(0xFF1A0B10)

/** Outline colour of unselected cards on the welcome screens. */
internal val BrandOutline = Color(0xFF3A1D25)

/** Secondary text colour on the welcome screens. */
internal val BrandMuted = Color(0xFFD9BCC3)

/** Tertiary text colour, for small print on the welcome screens. */
internal val BrandFaint = Color(0xFF9E7680)

/**
 * The animated background of the welcome screens: a near-black page lit by slowly drifting red
 * glows and a few faint specks of light. [intensity] (0..1) scales the glow so a step can brighten
 * or dim it with an animation. Motion stops when the desktop layout asks for a static ambience.
 */
@Composable
internal fun SignatureBackdrop(
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
) {
    val still = Desk.staticAmbience()
    val transition = rememberInfiniteTransition(label = "signature-backdrop")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(11_000, easing = LinearEasing), RepeatMode.Restart),
        label = "drift",
    )
    val breathe by transition.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe",
    )
    val glow by animateFloatAsState(intensity, tween(900, easing = FastOutSlowInEasing), label = "glow")
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(BrandNight)
        val phase = if (still) 0.2f else drift
        val pulse = if (still) 0.9f else breathe
        val angle = phase * 2f * PI.toFloat()
        val w = size.width
        val h = size.height

        // A wide crimson wash from the top, like the Home glow.
        drawRect(
            Brush.verticalGradient(
                0f to BrandCrimson.copy(alpha = 0.85f * glow),
                0.34f to Color(0xFF2A0C14).copy(alpha = 0.7f * glow),
                0.7f to BrandNight,
            ),
        )
        // Three soft lights orbiting slowly.
        val lights = listOf(
            Triple(Offset(w * (0.22f + 0.1f * cos(angle)), h * (0.18f + 0.06f * sin(angle))), w * 0.85f, BrandRed.copy(alpha = 0.42f)),
            Triple(Offset(w * (0.86f + 0.08f * sin(angle * 1.3f)), h * (0.36f + 0.08f * cos(angle))), w * 0.7f, BrandRedHot.copy(alpha = 0.22f)),
            Triple(Offset(w * (0.5f + 0.18f * sin(angle * 0.7f)), h * (0.92f + 0.04f * cos(angle * 1.7f))), w * 0.9f, BrandCrimson.copy(alpha = 0.55f)),
        )
        for ((center, radius, color) in lights) {
            val r = radius * pulse
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(color.copy(alpha = color.alpha * glow), Color.Transparent),
                    center = center,
                    radius = r,
                ),
                radius = r,
                center = center,
            )
        }
        // Faint specks, like light thrown by a mirror ball.
        for (i in 0 until 14) {
            val seed = i * 0.6180339f
            val t = (phase + seed) % 1f
            val x = w * ((seed * 7.3f) % 1f)
            val y = h * (1.05f - t * 1.1f)
            val twinkle = 0.5f + 0.5f * sin((t * 6f + i) * PI.toFloat())
            drawCircle(
                color = Color.White.copy(alpha = (0.05f + 0.1f * twinkle) * glow),
                radius = (1.1f + (i % 3) * 0.7f).dp.toPx(),
                center = Offset(x, y),
            )
        }
    }
}

/**
 * The Spotishit mark (the red mirror ball) with a breathing red halo behind it, a slow sway and
 * light flecks circling it. [entrance] (0..1) drives the first appearance: the ball scales up from
 * a point while the halo opens.
 */
@Composable
internal fun DiscoBall(
    size: Dp,
    modifier: Modifier = Modifier,
    entrance: Float = 1f,
    haloStrength: Float = 1f,
    spinning: Boolean = false,
) {
    val still = Desk.staticAmbience()
    val transition = rememberInfiniteTransition(label = "disco-ball")
    val halo by transition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(1_800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "halo",
    )
    val sway by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3_600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "sway",
    )
    val orbit by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (spinning) 1_600 else 7_000, easing = LinearEasing), RepeatMode.Restart),
        label = "orbit",
    )
    val haloScale = if (still) 1f else halo
    val swayValue = if (still) 0f else sway
    val orbitValue = if (still) 0f else orbit
    Box(modifier = modifier.size(size * 1.9f), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val base = this.size.minDimension / 2f
            val radius = base * haloScale * (0.4f + 0.6f * entrance)
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        BrandRedHot.copy(alpha = 0.55f * haloStrength * entrance),
                        BrandRed.copy(alpha = 0.22f * haloStrength * entrance),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
            // Light flecks orbiting the ball.
            val ring = base * 0.62f
            for (i in 0 until 8) {
                val a = (orbitValue + i / 8f) * 2f * PI.toFloat()
                val wobble = 1f + 0.08f * sin(a * 3f)
                val p = Offset(center.x + cos(a) * ring * wobble, center.y + sin(a) * ring * 0.42f * wobble)
                val front = sin(a) > 0f
                drawCircle(
                    color = Color.White.copy(alpha = (if (front) 0.7f else 0.25f) * entrance * haloStrength),
                    radius = (if (i % 2 == 0) 2.2f else 1.4f).dp.toPx(),
                    center = p,
                )
            }
        }
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = "Spotishit",
            modifier = Modifier
                .size(size * 1.5f)
                .graphicsLayer {
                    val s = 0.2f + 0.8f * entrance
                    scaleX = s
                    scaleY = s
                    alpha = entrance.coerceIn(0f, 1f)
                    rotationZ = swayValue * 4f + (1f - entrance) * -40f
                    translationY = swayValue * 3.dp.toPx()
                },
        )
    }
}

/**
 * Fades and lifts the element into place [delayMs] after it is first shown, so the parts of a
 * step arrive one after another.
 */
internal fun Modifier.riseIn(delayMs: Int, distance: Dp = 22.dp): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(delayMs.toLong())
        progress.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow))
    }
    this.graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        translationY = (1f - progress.value) * distance.toPx()
    }
}

/** Scales an element down slightly while it is pressed. */
internal fun Modifier.pressScale(interaction: MutableInteractionSource, pressed: Float = 0.96f): Modifier = composed {
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    this.scale(scale)
}

/**
 * The primary button of the welcome screens: signature red with a soft glow that breathes under
 * it, and a press animation. [enabled] false dims it and ignores taps.
 */
@Composable
internal fun GlowButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val transition = rememberInfiniteTransition(label = "glow-button")
    val breathe by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "button-glow",
    )
    val fade by animateFloatAsState(if (enabled) 1f else 0.38f, tween(260), label = "button-enabled")
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .pressScale(interaction)
            // A red shadow gives a soft glow that fades out a short way under the button, so it
            // never reaches the text below it.
            .shadow(
                elevation = if (enabled) (10f + 8f * (if (Desk.staticAmbience()) 0.8f else breathe)).dp else 0.dp,
                shape = shape,
                ambientColor = BrandRedHot,
                spotColor = BrandRed,
            )
            .alpha(fade)
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(BrandRed, BrandRedHot, BrandRed)))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Box(Modifier.size(10.dp))
            }
            Text(
                text = text,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
}

/** A quiet outlined button that pairs with [GlowButton]. */
@Composable
internal fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .pressScale(interaction)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Box(Modifier.size(10.dp))
            }
            Text(text = text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Small row of dots showing which welcome step is shown; the current dot stretches into a pill. */
@Composable
internal fun StepDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until count) {
            val active = i == current
            val width by animateFloatAsState(
                if (active) 22f else 7f,
                spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                label = "dot",
            )
            val alpha by animateFloatAsState(if (i <= current) 1f else 0.28f, tween(300), label = "dot-alpha")
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .height(7.dp)
                    .size(width = width.coerceAtLeast(1f).dp, height = 7.dp)
                    .clip(RoundedCornerShape(50))
                    .background((if (active) BrandRedHot else Color.White).copy(alpha = alpha)),
            )
        }
    }
}
