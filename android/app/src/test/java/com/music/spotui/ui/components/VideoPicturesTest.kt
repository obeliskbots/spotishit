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

import androidx.media3.common.Format
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

class VideoPicturesTest {
    private val period = DisplayFrames.period

    /** Plays [seconds] of a video with [fps] pictures a second and returns the share of frames that were known one picture ahead. */
    private fun foreseen(fps: Double, seconds: Int): Double {
        val start = 5_000_000_000L
        var right = 0
        val pictures = (fps * seconds).toInt()
        var expected = 0L
        for (picture in 0 until pictures) {
            val due = start + (picture * 1e9 / fps).toLong()
            // As Media3 does it: at the closest frame of the display, and handed over 0.8 of a frame before it.
            val shown = (due / period.toDouble()).roundToLong() * period
            VideoPictures.onVideoFrameAboutToBeRendered((picture * 1e6 / fps).toLong(), shown - period * 8 / 10, Format.Builder().build(), null)
            val frame = shown - DisplayFrames.lead
            if (abs(frame - expected) < period / 10) right++
            // The time between two pictures is known from the second one on.
            if (picture > 0) expected = VideoPictures.next(frame + period / 2)
        }
        return right / pictures.toDouble()
    }

    @Test
    fun theFrameOfTheNextPictureIsKnownAhead() {
        for (fps in listOf(23.976, 25.0, 29.97, 30.0)) {
            val share = foreseen(fps, 10)
            assertTrue("$fps pictures a second: $share", share > 0.9)
        }
    }
}
