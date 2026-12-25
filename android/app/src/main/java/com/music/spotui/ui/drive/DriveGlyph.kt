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
package com.music.spotui.ui.drive

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.svgPathNodes

/** The outline of the mark of Google Drive on its field: its edge and the seams between its three sides. */
private const val EDGE = "M30 0H57.3L87.3 52L73.5 78H13.7L0 53Z"
private const val SEAMS = "M30 0L59.8 53M87.3 53H27.5M13.7 78L43.65 25"

private val edge: Path by lazy { svgPathNodes(EDGE).toPath() }
private val seams: Path by lazy { svgPathNodes(SEAMS).toPath() }

/** The seams are a little finer than the edge, so that the field in the middle stays open. */
private const val SEAM_WIDTH = 0.85f

/** Draws the outline of the mark of Google Drive [width] wide around [at] in [color], its edge [stroke] thick. */
internal fun DrawScope.driveGlyph(at: Offset, width: Float, color: Color, stroke: Float) {
    val scale = width / DriveMark.WIDTH
    val line = stroke / scale
    withTransform({
        translate(at.x - width / 2f, at.y - DriveMark.HEIGHT * scale / 2f)
        scale(scale, scale, Offset.Zero)
    }) {
        drawPath(edge, color, style = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(seams, color, style = Stroke(line * SEAM_WIDTH, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The same outline in a ring, beside the marks of the menus ([com.music.spotui.ui.components.MenuGlyphs]). */
internal val DriveMenuGlyph: ImageVector by lazy {
    val white = SolidColor(Color.White)
    ImageVector.Builder("Google Drive", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(svgPathNodes("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12Z"), stroke = white, strokeLineWidth = 2f)
        val width = 11f
        val scale = width / DriveMark.WIDTH
        addGroup(
            scaleX = scale, scaleY = scale,
            translationX = 12f - width / 2f, translationY = 11.6f - DriveMark.HEIGHT * scale / 2f,
        )
        for ((path, line) in listOf(EDGE to 1.6f, SEAMS to 1.6f * SEAM_WIDTH)) addPath(
            svgPathNodes(path), stroke = white, strokeLineWidth = line / scale,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
        clearGroup()
    }.build()
}
