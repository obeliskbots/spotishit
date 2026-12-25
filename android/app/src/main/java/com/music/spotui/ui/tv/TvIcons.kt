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

package com.music.spotui.ui.tv

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.music.spotui.di.TrackRepeat

/*
 * The icons of the TV interface that the Material icon set of the app does not have. They are drawn
 * on a grid of 24 by 24 units.
 */

private fun icon(name: String, draw: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(draw).build()

private fun ImageVector.Builder.lines(color: Color, width: Float, draw: PathBuilder.() -> Unit) {
    path(
        stroke = SolidColor(color),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = draw,
    )
}

/** An icon made of white lines with round ends. */
private fun stroked(name: String, width: Float = 2f, draw: PathBuilder.() -> Unit): ImageVector =
    icon(name) { lines(Color.White, width, draw) }

/** An icon made of white areas. */
private fun filled(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    icon(name) { path(fill = SolidColor(Color.White), pathBuilder = draw) }

/** Lines from point to point; [points] holds the x and the y of each in turn. */
private fun PathBuilder.line(vararg points: Float) {
    moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
}

/** A closed shape with the corners [points], which holds the x and the y of each in turn. */
private fun PathBuilder.polygon(vararg points: Float) {
    line(*points)
    close()
}

private fun PathBuilder.box(left: Float, top: Float, right: Float, bottom: Float) {
    polygon(left, top, right, top, right, bottom, left, bottom)
}

/** A circle around [x] and [y], from its right end around and back to it. */
private fun PathBuilder.circle(x: Float, y: Float, radius: Float) {
    moveTo(x + radius, y)
    arcTo(radius, radius, 0f, true, true, x - radius, y)
    arcTo(radius, radius, 0f, true, true, x + radius, y)
    close()
}

/** Icons of buttons and notices. */
object TvIcons {
    val Play: ImageVector get() = Icons.Filled.PlayArrow
    val Check: ImageVector get() = Icons.Filled.Check
    val Info: ImageVector get() = Icons.Filled.Info
    val Refresh: ImageVector get() = Icons.Filled.Refresh

    val Pause: ImageVector by lazy {
        filled("TvPause") {
            box(6f, 5f, 10f, 19f)
            box(14f, 5f, 18f, 19f)
        }
    }

    val Next: ImageVector by lazy {
        filled("TvNext") {
            polygon(6f, 6f, 14.5f, 12f, 6f, 18f)
            box(16f, 6f, 18.5f, 18f)
        }
    }

    val Previous: ImageVector by lazy {
        filled("TvPrevious") {
            box(5.5f, 6f, 8f, 18f)
            polygon(18f, 6f, 9.5f, 12f, 18f, 18f)
        }
    }

    /** Three dots beside each other. */
    val More: ImageVector by lazy {
        filled("TvMore") {
            for (x in floatArrayOf(6f, 12f, 18f)) {
                // One arc ends just beside its start and so goes around almost the whole circle.
                moveTo(x, 10.2f)
                arcTo(1.8f, 1.8f, 0f, true, true, x - 0.01f, 10.2f)
                close()
            }
        }
    }

    val Moon: ImageVector by lazy {
        filled("TvMoon") {
            moveTo(19.5f, 14.5f)
            curveTo(18.1f, 15.1f, 16.6f, 15.4f, 15f, 15.4f)
            curveTo(10.3f, 15.4f, 6.6f, 11.7f, 6.6f, 7f)
            curveTo(6.6f, 5.4f, 7f, 3.9f, 7.7f, 2.6f)
            curveTo(4.4f, 4.1f, 2.2f, 7.4f, 2.2f, 11.3f)
            curveTo(2.2f, 16.5f, 6.4f, 20.8f, 11.7f, 20.8f)
            curveTo(15.5f, 20.8f, 18.8f, 18.6f, 20.3f, 15.3f)
            close()
        }
    }

    val Tv: ImageVector by lazy {
        stroked("TvScreen") {
            box(3f, 5f, 21f, 16f)
            line(8f, 20f, 16f, 20f)
        }
    }

    val Phone: ImageVector by lazy {
        stroked("TvPhone") {
            box(7f, 3f, 17f, 21f)
            line(11f, 18f, 13f, 18f)
        }
    }

    val Pin: ImageVector by lazy {
        filled("TvPin") {
            polygon(
                14f, 4f, 20f, 10f, 18f, 12f, 16f, 11f, 12f, 15f, 13f, 18f, 11f, 20f,
                8f, 16f, 4f, 20f, 8f, 12f, 4f, 9f, 6f, 7f, 9f, 8f, 13f, 4f,
            )
        }
    }
}

/**
 * Navigation and transport glyphs in two weights: an outline used while a tab is idle and a filled
 * form used for the active tab, as large-screen music clients do.
 */
object TvGlyphs {
    val HomeOutline: ImageVector by lazy {
        stroked("TvHomeOutline") {
            polygon(
                4f, 10.6f, 12f, 4f, 20f, 10.6f, 20f, 20f, 14.6f, 20f,
                14.6f, 14.4f, 9.4f, 14.4f, 9.4f, 20f, 4f, 20f,
            )
        }
    }

    val HomeFilled: ImageVector by lazy {
        filled("TvHomeFilled") {
            polygon(
                12f, 2.7f, 21f, 10.1f, 21f, 21f, 14.6f, 21f, 14.6f, 15.2f,
                9.4f, 15.2f, 9.4f, 21f, 3f, 21f, 3f, 10.1f,
            )
        }
    }

    val SearchOutline: ImageVector by lazy { stroked("TvSearchOutline") { magnifier() } }

    val SearchBold: ImageVector by lazy { stroked("TvSearchBold", width = 3f) { magnifier() } }

    val LibraryOutline: ImageVector by lazy {
        stroked("TvLibraryOutline") {
            line(4.5f, 4f, 4.5f, 20f)
            line(9f, 4f, 9f, 20f)
            polygon(13.2f, 5.2f, 16.1f, 4.4f, 20.2f, 19.2f, 17.3f, 20f)
        }
    }

    val LibraryFilled: ImageVector by lazy {
        filled("TvLibraryFilled") {
            box(3.3f, 3.5f, 5.9f, 20.5f)
            box(7.8f, 3.5f, 10.4f, 20.5f)
            polygon(12.4f, 4.6f, 16.6f, 3.4f, 21.2f, 19.6f, 17f, 20.8f)
        }
    }

    val Mic: ImageVector by lazy {
        stroked("TvMic") {
            moveTo(9f, 6f)
            arcTo(3f, 3f, 0f, false, true, 15f, 6f)
            lineTo(15f, 11f)
            arcTo(3f, 3f, 0f, false, true, 9f, 11f)
            close()
            moveTo(5.5f, 10.5f)
            quadTo(5.5f, 17f, 12f, 17f)
            quadTo(18.5f, 17f, 18.5f, 10.5f)
            line(12f, 17f, 12f, 21f)
        }
    }

    val Queue: ImageVector by lazy {
        stroked("TvQueueGlyph") {
            line(4f, 6f, 20f, 6f)
            line(4f, 12f, 20f, 12f)
            line(4f, 18f, 13f, 18f)
            polygon(16f, 15.5f, 20.5f, 18f, 16f, 20.5f)
        }
    }

    val Devices: ImageVector by lazy {
        stroked("TvDevicesGlyph") {
            box(3f, 5f, 16f, 14f)
            line(6f, 18f, 12f, 18f)
            box(18f, 9f, 21f, 19f)
        }
    }

    val HeartOutline: ImageVector by lazy {
        stroked("TvHeartOutline") {
            moveTo(12f, 20f)
            curveTo(5f, 15.5f, 3f, 12.2f, 3f, 8.8f)
            curveTo(3f, 6.1f, 5.1f, 4f, 7.7f, 4f)
            curveTo(9.5f, 4f, 11f, 5f, 12f, 6.6f)
            curveTo(13f, 5f, 14.5f, 4f, 16.3f, 4f)
            curveTo(18.9f, 4f, 21f, 6.1f, 21f, 8.8f)
            curveTo(21f, 12.2f, 19f, 15.5f, 12f, 20f)
            close()
        }
    }

    /** A white disc with a black check. */
    val CheckCircle: ImageVector by lazy {
        icon("TvCheckCircle") {
            path(fill = SolidColor(Color.White)) { circle(12f, 12f, 10f) }
            lines(Color.Black, 2.2f) { line(7.5f, 12.3f, 10.6f, 15.3f, 16.6f, 9f) }
        }
    }

    private val shuffle by lazy { stroked("TvShuffleGlyph") { shuffleArrows() } }

    private val smartShuffle by lazy {
        stroked("TvSmartShuffleGlyph") {
            shuffleArrows()
            line(5f, 1.5f, 5f, 4.5f)
            line(3.5f, 3f, 6.5f, 3f)
        }
    }

    /** The shuffle arrows; those of [smart] shuffle have a small sparkle at the top left. */
    fun shuffle(smart: Boolean): ImageVector = if (smart) smartShuffle else shuffle

    private val repeatOff by lazy { stroked("TvRepeatGlyph") { repeatLoop() } }

    private val repeatOnce by lazy {
        stroked("TvRepeatOnceGlyph") {
            repeatLoop()
            // The number 1 inside the loop.
            line(10.5f, 11f, 12.5f, 9.8f, 12.5f, 14.2f)
        }
    }

    private val repeatTrack by lazy {
        stroked("TvRepeatTrackGlyph") {
            repeatLoop()
            // An infinity sign inside the loop: the song repeats until repeat is changed.
            moveTo(12f, 12f)
            curveTo(10.6f, 10.3f, 8.6f, 10.3f, 8.6f, 12f)
            curveTo(8.6f, 13.7f, 10.6f, 13.7f, 12f, 12f)
            curveTo(13.4f, 10.3f, 15.4f, 10.3f, 15.4f, 12f)
            curveTo(15.4f, 13.7f, 13.4f, 13.7f, 12f, 12f)
        }
    }

    /** The loop of the repeat button, with a sign inside for the modes that repeat the song. */
    fun repeat(mode: TrackRepeat): ImageVector =
        when (mode) {
            TrackRepeat.ONCE -> repeatOnce
            TrackRepeat.ON -> repeatTrack
            else -> repeatOff
        }

    private fun PathBuilder.magnifier() {
        circle(10.5f, 10.5f, 6.5f)
        line(15.4f, 15.4f, 20.5f, 20.5f)
    }

    private fun PathBuilder.shuffleArrows() {
        moveTo(3f, 7f)
        lineTo(7f, 7f)
        curveTo(11f, 7f, 13f, 17f, 17f, 17f)
        lineTo(20.5f, 17f)
        moveTo(3f, 17f)
        lineTo(7f, 17f)
        curveTo(8.6f, 17f, 9.7f, 15.4f, 10.6f, 13.6f)
        moveTo(13.4f, 10.4f)
        curveTo(14.3f, 8.6f, 15.4f, 7f, 17f, 7f)
        lineTo(20.5f, 7f)
        line(18f, 4.5f, 20.5f, 7f, 18f, 9.5f)
        line(18f, 14.5f, 20.5f, 17f, 18f, 19.5f)
    }

    private fun PathBuilder.repeatLoop() {
        moveTo(4f, 12f)
        lineTo(4f, 10f)
        curveTo(4f, 8.3f, 5.3f, 7f, 7f, 7f)
        lineTo(19.5f, 7f)
        line(17f, 4.5f, 19.5f, 7f, 17f, 9.5f)
        moveTo(20f, 12f)
        lineTo(20f, 14f)
        curveTo(20f, 15.7f, 18.7f, 17f, 17f, 17f)
        lineTo(4.5f, 17f)
        line(7f, 14.5f, 4.5f, 17f, 7f, 19.5f)
    }
}
