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

package com.music.spotui.ui.components

import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp

/**
 * Compose calls for Java code. Functions that take or return a colour, a length or a size have
 * generated names Java cannot write, so they are offered here with plain numbers: lengths in dp,
 * and colours either as ARGB or as the packed value of [Color].
 */
object ComposeDraw {
    /** The Android canvas [scope] draws on. */
    @JvmStatic
    fun canvas(scope: DrawScope): Canvas = scope.drawContext.canvas.nativeCanvas

    /** The width of [scope] in pixels. */
    @JvmStatic
    fun width(scope: DrawScope): Float = scope.size.width

    /** The height of [scope] in pixels. */
    @JvmStatic
    fun height(scope: DrawScope): Float = scope.size.height

    /** [modifier] with a background in the packed colour [color]. */
    @JvmStatic
    fun background(modifier: Modifier, color: Long, shape: Shape): Modifier =
        modifier.background(Color(color.toULong()), shape)

    /** [modifier] with space below its content. */
    @JvmStatic
    fun bottomPadding(modifier: Modifier, dp: Float): Modifier = modifier.padding(bottom = dp.dp)

    /** [modifier] with this height. */
    @JvmStatic
    fun height(modifier: Modifier, dp: Float): Modifier = modifier.height(dp.dp)

    /** [modifier] with this width. */
    @JvmStatic
    fun width(modifier: Modifier, dp: Float): Modifier = modifier.width(dp.dp)

    /** A shape whose corners all have the radius [dp]. */
    @JvmStatic
    fun roundedCorners(dp: Float): RoundedCornerShape = RoundedCornerShape(dp.dp)

    /** A vertical gradient through the ARGB colours [stops], evenly spaced from top to bottom. */
    @JvmStatic
    fun verticalGradient(stops: IntArray): Brush = Brush.verticalGradient(stops.map { Color(it) })

    /** A brush of the ARGB colour [argb]. */
    @JvmStatic
    fun solid(argb: Int): Brush = SolidColor(Color(argb))
}
