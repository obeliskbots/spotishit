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

package com.music.spotui.video

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Line and filled icons drawn for the music video controls. */
internal object VideoIcons {
    private fun stroked(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = com.music.spotui.ui.components.svgPathNodes(path),
                fill = null,
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()

    private fun filled(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = com.music.spotui.ui.components.svgPathNodes(path), fill = SolidColor(Color.White))
            .build()

    /** Four corners pointing outwards. */
    val enterFullscreen: ImageVector by lazy { stroked("EnterFullscreen", "M4,9V4H9M15,4H20V9M20,15V20H15M9,20H4V15") }

    /** Four corners pointing inwards. */
    val exitFullscreen: ImageVector by lazy { stroked("ExitFullscreen", "M9,4V9H4M20,9H15V4M15,20V15H20M4,15H9V20") }

    val play: ImageVector by lazy { filled("Play", "M8,5.2V18.8C8,19.6 8.9,20.1 9.6,19.6L19.7,12.8C20.3,12.4 20.3,11.6 19.7,11.2L9.6,4.4C8.9,3.9 8,4.4 8,5.2Z") }

    val pause: ImageVector by lazy { filled("Pause", "M6.5,4H9.5A1,1 0 0 1 10.5,5V19A1,1 0 0 1 9.5,20H6.5A1,1 0 0 1 5.5,19V5A1,1 0 0 1 6.5,4ZM14.5,4H17.5A1,1 0 0 1 18.5,5V19A1,1 0 0 1 17.5,20H14.5A1,1 0 0 1 13.5,19V5A1,1 0 0 1 14.5,4Z") }

    val next: ImageVector by lazy { filled("Next", "M5,5.6V18.4C5,19.2 5.9,19.7 6.6,19.2L15,13.2V18.5A1,1 0 0 0 17,18.5V5.5A1,1 0 0 0 15,5.5V10.8L6.6,4.8C5.9,4.3 5,4.8 5,5.6Z") }

    val previous: ImageVector by lazy { filled("Previous", "M19,5.6V18.4C19,19.2 18.1,19.7 17.4,19.2L9,13.2V18.5A1,1 0 0 1 7,18.5V5.5A1,1 0 0 1 9,5.5V10.8L17.4,4.8C18.1,4.3 19,4.8 19,5.6Z") }
}
