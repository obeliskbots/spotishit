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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Relative moves become the absolute moves SVG means, so icons draw alike on every Android version. */
class SvgPathTest {

    @Test
    fun aMoveAfterACloseStartsFromTheClosedShape() {
        // The lyrics pause sign: the second bar starts at (14, 5), not below the first bar.
        val nodes = svgPathNodes("M6 5h4v14H6zm8 0h4v14h-4z")
        val moves = nodes.filterIsInstance<PathNode.MoveTo>()
        assertEquals(listOf(PathNode.MoveTo(6f, 5f), PathNode.MoveTo(14f, 5f)), moves)
        assertTrue(nodes.none { it is PathNode.RelativeMoveTo })
    }

    @Test
    fun movesAfterCurvesAndLinesFollowTheCurrentPoint() {
        val moves = svgPathNodes("M2 2l3 4c1 1 2 2 3 3m1 1h1").filterIsInstance<PathNode.MoveTo>()
        assertEquals(listOf(PathNode.MoveTo(2f, 2f), PathNode.MoveTo(9f, 10f)), moves)
    }

    @Test
    fun pathsWithoutRelativeMovesAreUnchanged() {
        val nodes = svgPathNodes("M5 5h2v14H5zM19 5v14L8 12z")
        assertEquals(2, nodes.count { it is PathNode.MoveTo })
    }
}
