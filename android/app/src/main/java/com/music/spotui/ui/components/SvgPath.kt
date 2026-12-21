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

import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser

/**
 * Parses SVG path data for Compose drawing, with every move made absolute.
 *
 * Compose passes a relative move ("m") to the platform path as a relative move. Android 11 and
 * older measure a relative move that follows a closed shape ("z") from the last point drawn
 * instead of from the start of that shape, as SVG does, so an icon such as a pause sign
 * ("…H6zm8 0…") came out with its second bar shifted down. Absolute moves are drawn the same on
 * every version.
 */
fun svgPathNodes(pathData: String): List<PathNode> =
    PathParser().parsePathString(pathData).toNodes().withAbsoluteMoves()

/**
 * The same path with each relative move replaced by the absolute move it means under the SVG
 * rules: relative to the current point, which a close returns to the start of the closed shape.
 * Every other node is kept as it is.
 */
fun List<PathNode>.withAbsoluteMoves(): List<PathNode> {
    if (none { it is PathNode.RelativeMoveTo }) return this
    var x = 0f
    var y = 0f
    var startX = 0f
    var startY = 0f
    return map { node ->
        when (node) {
            is PathNode.Close -> { x = startX; y = startY; node }
            is PathNode.RelativeMoveTo -> {
                x += node.dx; y += node.dy; startX = x; startY = y
                PathNode.MoveTo(x, y)
            }
            is PathNode.MoveTo -> { x = node.x; y = node.y; startX = x; startY = y; node }
            is PathNode.RelativeLineTo -> { x += node.dx; y += node.dy; node }
            is PathNode.LineTo -> { x = node.x; y = node.y; node }
            is PathNode.RelativeHorizontalTo -> { x += node.dx; node }
            is PathNode.HorizontalTo -> { x = node.x; node }
            is PathNode.RelativeVerticalTo -> { y += node.dy; node }
            is PathNode.VerticalTo -> { y = node.y; node }
            is PathNode.RelativeCurveTo -> { x += node.dx3; y += node.dy3; node }
            is PathNode.CurveTo -> { x = node.x3; y = node.y3; node }
            is PathNode.RelativeReflectiveCurveTo -> { x += node.dx2; y += node.dy2; node }
            is PathNode.ReflectiveCurveTo -> { x = node.x2; y = node.y2; node }
            is PathNode.RelativeQuadTo -> { x += node.dx2; y += node.dy2; node }
            is PathNode.QuadTo -> { x = node.x2; y = node.y2; node }
            is PathNode.RelativeReflectiveQuadTo -> { x += node.dx; y += node.dy; node }
            is PathNode.ReflectiveQuadTo -> { x = node.x; y = node.y; node }
            is PathNode.RelativeArcTo -> { x += node.arcStartDx; y += node.arcStartDy; node }
            is PathNode.ArcTo -> { x = node.arcStartX; y = node.arcStartY; node }
        }
    }
}
