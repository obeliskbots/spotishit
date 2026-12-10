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

package com.music.spotui.audio

/**
 * One analysis frame from [BeatSpectrumAnalyzer]: five smoothed band levels in `[0, 1]` and a
 * beat envelope that jumps to 1 on a detected beat and decays by a factor of 0.63 per frame.
 *
 * Equality compares the level contents, so two frames with equal values are equal.
 */
data class BeatSpectrumFrame(
    val levels: FloatArray,
    val beat: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BeatSpectrumFrame) return false
        return levels.contentEquals(other.levels) && beat.compareTo(other.beat) == 0
    }

    override fun hashCode(): Int = levels.contentHashCode() * 31 + beat.hashCode()

    override fun toString(): String =
        "BeatSpectrumFrame(levels=${levels.contentToString()}, beat=$beat)"
}
