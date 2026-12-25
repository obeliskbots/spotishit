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

package com.music.spotui.vibes

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.LookUi
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** The outline covers are cut to for this choice; [corner] is the corner a [CoverShape.SOFT] cover has, in dp. */
fun CoverShape.outline(corner: Float): Shape = when (this) {
    CoverShape.SOFT -> LookUi.round(corner)
    CoverShape.SQUARE -> RectangleShape
    CoverShape.CIRCLE -> CircleShape
    CoverShape.SQUIRCLE -> Squircle
    CoverShape.LEAF -> Leaf
    CoverShape.HEXAGON -> Hexagon
    CoverShape.FLOWER -> Flower
}

/** [outline] for a small sample: a soft cover gets exactly [corner] dp, whatever the current look's corners are. */
internal fun CoverShape.sample(corner: Float): Shape = if (this == CoverShape.SOFT) RoundedCornerShape(corner.dp) else outline(corner)

/** A superellipse: between a square and a circle, without a seam between side and corner. */
private val Squircle: Shape = GenericShape { size, _ ->
    val a = size.width / 2
    val b = size.height / 2
    val steps = 72
    for (i in 0 until steps) {
        val t = 2 * PI * i / steps
        val c = cos(t)
        val s = sin(t)
        val x = a + a * (sign(c) * abs(c).pow(0.5)).toFloat()
        val y = b + b * (sign(s) * abs(s).pow(0.5)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** Two opposite corners round and the other two sharp. */
private val Leaf: Shape = RoundedCornerShape(topStartPercent = 42, topEndPercent = 6, bottomEndPercent = 42, bottomStartPercent = 6)

/** A hexagon standing on a point, with its corners slightly rounded. */
private val Hexagon: Shape = GenericShape { size, _ ->
    val cx = size.width / 2
    val cy = size.height / 2
    val r = min(cx, cy)
    val points = (0 until 6).map {
        val t = PI / 3 * it - PI / 2
        (cx + r * cos(t).toFloat()) to (cy + r * sin(t).toFloat())
    }
    for (i in points.indices) {
        val (px, py) = points[i]
        val (ax, ay) = points[(i + 5) % 6]
        val (bx, by) = points[(i + 1) % 6]
        val round = 0.16f
        val startX = px + (ax - px) * round
        val startY = py + (ay - py) * round
        if (i == 0) moveTo(startX, startY) else lineTo(startX, startY)
        quadraticTo(px, py, px + (bx - px) * round, py + (by - py) * round)
    }
    close()
}

/** Eight soft petals around the middle. */
private val Flower: Shape = GenericShape { size, _ ->
    val cx = size.width / 2
    val cy = size.height / 2
    val steps = 144
    for (i in 0 until steps) {
        val t = 2 * PI * i / steps
        val r = 0.93 + 0.07 * cos(8 * t)
        val x = cx + cx * (r * cos(t)).toFloat()
        val y = cy + cy * (r * sin(t)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}
