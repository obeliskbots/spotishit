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

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

/** A line icon tinted [tint]. */
@Composable
fun WearIcon(icon: ImageVector, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Image(
        painter = rememberVectorPainter(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier.size(size),
    )
}

/** A round button with an icon, which a screen reader reads as [label]; [filled] gives it the accent colour. */
@Composable
fun RoundButton(
    icon: ImageVector,
    label: String,
    size: Dp,
    onClick: () -> Unit,
    filled: Boolean = false,
    accent: Color = WearColors.Accent,
    tint: Color = WearColors.Text,
    enabled: Boolean = true,
) {
    val background = when {
        filled -> accent
        else -> WearColors.SurfaceHigh.copy(alpha = 0.72f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        WearIcon(icon, if (filled) WearColors.OnAccent else tint.copy(alpha = if (enabled) 1f else 0.4f), size * 0.5f)
    }
}

/** A screen with the time at the top and a scrolling list in the middle. */
@Composable
fun ListScreen(title: String, content: ScalingLazyListScope.() -> Unit) {
    val state = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WearColors.Black)) {
        ScalingLazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 28.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Text(
                    text = title,
                    color = WearColors.Accent,
                    fontFamily = Montserrat,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                )
            }
            content()
        }
        TimeText()
    }
}

/**
 * One row of a list, in the grouped-row look of the phone app's settings: a rounded dark row with
 * an icon, a title and an optional second line.
 */
@Composable
fun ListRow(
    title: String,
    subtitle: String = "",
    icon: ImageVector? = null,
    selected: Boolean = false,
    accent: Color = WearColors.Accent,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else WearColors.Surface)
            .clickable(onClick = onClick)
            .semantics { if (selected) this.selected = true }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            WearIcon(icon, if (selected) accent else WearColors.Text, 20.dp)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (selected) accent else WearColors.Text,
                fontFamily = Montserrat,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    color = WearColors.TextDim,
                    fontFamily = Montserrat,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(6.dp))
            trailing()
        }
    }
}

/** A centred message with an optional button, for empty and error states. */
@Composable
fun Message(text: String, icon: ImageVector? = null, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            WearIcon(icon, WearColors.Accent, 28.dp)
            Spacer(Modifier.height(8.dp))
        }
        Text(
            text = text,
            color = WearColors.TextDim,
            fontFamily = Montserrat,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(WearColors.Accent)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text(action, color = WearColors.OnAccent, fontFamily = Montserrat, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

/**
 * Runs [block] while the page is in front, and again from its start when it comes back or one of
 * [keys] changes. A dimmed display and a page under another one end it.
 */
@Composable
internal fun WhileInFront(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, *keys) { owner.repeatOnLifecycle(Lifecycle.State.RESUMED, block) }
}

/** The time between two pictures of a repeated motion, the same as in the phone app. */
internal const val MOTION_STEP_MS = 33L

/** The milliseconds since a repeated motion began, in steps of [MOTION_STEP_MS]. Read it while drawing. */
@Composable
internal fun motionTime(): LongState {
    val time = remember { mutableLongStateOf(0L) }
    WhileInFront {
        val start = withFrameMillis { it } - time.longValue
        while (true) {
            // The frame after the pause is the one that is due.
            delay(MOTION_STEP_MS - FRAME_MS)
            withFrameMillis { time.longValue = it - start }
        }
    }
    return time
}

private const val FRAME_MS = 16L

/** A spinning arc in the accent colour, which is drawn once and turned. */
@Composable
fun Spinner(size: Dp = 28.dp, color: Color = WearColors.Accent) {
    val spin = rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Canvas(Modifier.size(size).graphicsLayer { rotationZ = angle }) {
        val stroke = 3.dp.toPx()
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(this.size.width - stroke, this.size.height - stroke),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** Three bars that move while [playing], as the phone app marks the playing row. */
@Composable
fun PlayingBars(color: Color, playing: Boolean, modifier: Modifier = Modifier) {
    val time = if (playing) motionTime() else null
    Canvas(modifier.size(14.dp).graphicsLayer()) {
        val w = size.width / 5f
        for ((i, bar) in BARS.withIndex()) {
            val h = size.height * (time?.let { bar.heightAt(it.longValue) } ?: bar.resting)
            drawRoundRect(
                color = color,
                topLeft = Offset(i * 2 * w, size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2, w / 2),
            )
        }
    }
}

/** One of the [PlayingBars]: it goes [from] one height [to] the other in [periodMs] and back again. */
private class Bar(val from: Float, val to: Float, val periodMs: Long, val resting: Float) {
    fun heightAt(ms: Long): Float {
        val way = (ms % periodMs) / periodMs.toFloat()
        return lerp(from, to, FastOutSlowInEasing.transform(if (ms / periodMs % 2 == 0L) way else 1f - way))
    }
}

private val BARS = listOf(Bar(0.3f, 1f, 420, 0.4f), Bar(1f, 0.35f, 520, 0.7f), Bar(0.5f, 0.9f, 360, 0.5f))
