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
package com.music.spotui.ui.bedtime

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.bedtime.BedtimePlan
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.BrandRedHot
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** The two ends of the night: indigo when it begins, the red of the app when it ends. */
internal val NightBlue = Color(0xFF6C74FF)

/** Times move in steps of this many minutes. */
private const val STEP = 5

/** Steps of a screen reader are longer: a quarter of an hour. */
private const val SPOKEN_STEP = 15

/** What a finger moves on the dial. */
internal enum class Grip { START, END, NIGHT }

/** The minute of the day at [angle], clockwise from midnight at the top, in degrees. */
internal fun minuteAt(angle: Float): Int = Math.floorMod((angle / 360f * BedtimePlan.DAY / STEP).roundToInt() * STEP, BedtimePlan.DAY)

/** What a finger takes that touches the dial at [minute]: an end of the night within [reach] minutes, the night, or nothing. */
internal fun gripAt(plan: BedtimePlan, minute: Int, reach: Int): Grip? {
    fun away(from: Int): Int = Math.floorMod(minute - from, BedtimePlan.DAY).let { minOf(it, BedtimePlan.DAY - it) }
    val start = away(plan.from)
    val end = away(plan.to)
    return when {
        minOf(start, end) <= reach -> if (start <= end) Grip.START else Grip.END
        Math.floorMod(minute - plan.from, BedtimePlan.DAY) < plan.length -> Grip.NIGHT
        else -> null
    }
}

/**
 * A dial of 24 hours with midnight at the top. The night of [plan] lies on it as an arc from the moon
 * to the sun; both can be moved, and so can the arc between them.
 */
@Composable
internal fun BedtimeDial(plan: BedtimePlan, size: Dp, onChange: (BedtimePlan) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(plan)
    val change by rememberUpdatedState(onChange)
    val view = LocalView.current
    val ring = size * 0.105f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .pointerInput(ring) {
                val middle = Offset(this.size.width / 2f, this.size.height / 2f)
                fun minute(at: Offset): Int = minuteAt(((atan2(at.y - middle.y, at.x - middle.x) * 180f / PI.toFloat()) + 450f) % 360f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val away = hypot(down.position.x - middle.x, down.position.y - middle.y)
                    // Only the ring takes the finger, so that the page still scrolls from its middle.
                    if (away < middle.x - ring.toPx() * 2.2f || away > middle.x + ring.toPx()) return@awaitEachGesture
                    val grip = gripAt(current, minute(down.position), REACH) ?: return@awaitEachGesture
                    down.consume()
                    var last = minute(down.position)
                    drag(down.id) { finger ->
                        finger.consume()
                        val now = minute(finger.position)
                        if (now == last) return@drag
                        val plan = current
                        change(
                            when (grip) {
                                Grip.START -> plan.startingAt(now)
                                Grip.END -> plan.endingAt(now)
                                Grip.NIGHT -> plan.copy(
                                    from = Math.floorMod(plan.from + now - last, BedtimePlan.DAY),
                                    to = Math.floorMod(plan.to + now - last, BedtimePlan.DAY),
                                )
                            },
                        )
                        if (now / 60 != last / 60) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        last = now
                    }
                }
            }
            .drawWithCache {
                val line = ring.toPx()
                val box = Size(this.size.width - line, this.size.height - line)
                val corner = Offset(line / 2f, line / 2f)
                val sweep = plan.length * 360f / BedtimePlan.DAY
                val share = sweep / 360f
                // The gradient runs along the night; the round ends lie a little outside of it.
                val night = Brush.sweepGradient(0f to NightBlue, share * 0.35f to NightBlue, share to BrandRedHot, (share + 1f) / 2f to BrandRedHot, (share + 1f) / 2f to NightBlue, 1f to NightBlue)
                val marks = this.size.width / 2f - line * 1.45f
                onDrawBehind {
                    drawArc(Color.White.copy(alpha = 0.07f), 0f, 360f, false, corner, box, style = Stroke(line))
                    for (hour in 0 until 24) {
                        val turn = hour * PI.toFloat() / 12f
                        val away = Offset(sin(turn), -cos(turn))
                        val long = hour % 6 == 0
                        drawLine(
                            Color.White.copy(alpha = if (long) 0.5f else 0.18f),
                            center + away * marks, center + away * (marks - line * if (long) 0.26f else 0.16f),
                            strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round,
                        )
                    }
                    rotate(plan.from * 360f / BedtimePlan.DAY - 90f) {
                        drawArc(night, 0f, sweep, false, corner, box, style = Stroke(line, cap = StrokeCap.Round))
                    }
                }
            },
    ) {
        for (hour in listOf(0, 12)) {
            Text(
                Lang.name(DateText.hour(hour)),
                color = BrandFaint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.onDial(hour * 60, size / 2f - ring * 2.45f),
            )
        }
        Knob("moon", NightBlue, ring, Modifier.onDial(plan.from, (size - ring) / 2f))
        Knob("glow", BrandRedHot, ring, Modifier.onDial(plan.to, (size - ring) / 2f))
        val hours = size / 2f - ring * 2.45f - with(LocalDensity.current) { 11.sp.toDp() * 0.7f }
        Column(Modifier.within(size / 2f - ring * 1.2f, hours), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TimeLine("Bedtime", "moon", NightBlue, plan.from) { change(current.startingAt(it)) }
            TimeLine("Wake up", "glow", BrandRedHot, plan.to) { change(current.endingAt(it)) }
        }
    }
}

/** A finger takes an end of the night within this many minutes of it. */
private const val REACH = 55

/** Places an element [away] from the middle of the dial, where [minute] is. */
private fun Modifier.onDial(minute: Int, away: Dp): Modifier {
    val turn = minute * 2f * PI.toFloat() / BedtimePlan.DAY
    return absoluteOffset(away * sin(turn), -away * cos(turn))
}

/** Draws the element smaller when large text makes it reach over a circle of [radius] or higher than [above] its middle. */
private fun Modifier.within(radius: Dp, above: Dp): Modifier = layout { element, _ ->
    val whole = element.measure(Constraints())
    val fit = minOf(1f, 2f * radius.toPx() / hypot(whole.width.toFloat(), whole.height.toFloat()), 2f * above.toPx() / whole.height)
    layout((whole.width * fit).roundToInt(), (whole.height * fit).roundToInt()) {
        whole.placeWithLayer(0, 0) {
            scaleX = fit
            scaleY = fit
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}

/** One end of the night on the dial. */
@Composable
private fun Knob(icon: String, color: Color, ring: Dp, modifier: Modifier) {
    val width = ring * 0.78f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(width).drawWithCache { onDrawBehind { drawCircle(BrandNight) } },
    ) { LineIcon(icon, color, width * 0.68f) }
}

/** The [minute] of the day as the language writes it. */
internal fun timeText(minute: Int): String = DateText.of(LocalTime.of(minute / 60, minute % 60), "jm")

/** The time of one end of the night, which a screen reader can change. */
@Composable
private fun TimeLine(name: String, icon: String, color: Color, minute: Int, onMinute: (Int) -> Unit) {
    val time = timeText(minute)
    val steps = BedtimePlan.DAY / SPOKEN_STEP
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = Lang.t(name)
            stateDescription = time
            progressBarRangeInfo = ProgressBarRangeInfo((minute / SPOKEN_STEP).toFloat(), 0f..(steps - 1).toFloat(), steps - 2)
            setProgress { step ->
                onMinute(step.roundToInt().coerceIn(0, steps - 1) * SPOKEN_STEP)
                true
            }
        },
    ) {
        LineIcon(icon, color, 17.dp)
        Text(
            Lang.name(time),
            color = Color.White,
            fontSize = 23.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
