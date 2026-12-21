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

package com.music.spotui.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** A four-pointed sparkle with a smaller one beside it, for the "Skip to the best part" menu row. */
internal val BestPartIcon: ImageVector by lazy {
    ImageVector.Builder(name = "BestPart", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes(
                "M10,3Q11,10 17,11Q11,12 10,19Q9,12 3,11Q9,10 10,3Z" +
                    "M18,14Q18.5,17 21,17.5Q18.5,18 18,21Q17.5,18 15,17.5Q17.5,17 18,14Z",
            ),
            fill = SolidColor(Color.White),
        )
        .build()
}

/** A lyric line under a cover, for the "Lyrics under the cover" menu row. */
internal val LyricLineIcon: ImageVector by lazy {
    ImageVector.Builder(name = "LyricLine", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes(
                "M7,3.5H17A1.5,1.5 0 0 1 18.5,5V13A1.5,1.5 0 0 1 17,14.5H7A1.5,1.5 0 0 1 5.5,13V5A1.5,1.5 0 0 1 7,3.5Z" +
                    "M4,18.5H20M7,21.5H17",
            ),
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** A dot beside a short line, for the "Source and quality" menu row. */
internal val SourceLineIcon: ImageVector by lazy {
    ImageVector.Builder(name = "SourceLine", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes("M5,12m-2.5,0a2.5,2.5 0 1,0 5,0a2.5,2.5 0 1,0 -5,0"),
            fill = SolidColor(Color.White),
        )
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes("M10.5,12H21M10.5,7.5H17M10.5,16.5H18.5"),
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
        )
        .build()
}
