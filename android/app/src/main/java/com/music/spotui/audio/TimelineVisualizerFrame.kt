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
 * A visualizer frame derived from a [SpotifyBeatTimeline] for a playback position: five band
 * levels and a beat value. Equality compares the level contents.
 */
data class TimelineVisualizerFrame(
    val levels: FloatArray,
    val beat: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TimelineVisualizerFrame) return false
        return levels.contentEquals(other.levels) && beat.compareTo(other.beat) == 0
    }

    override fun hashCode(): Int = levels.contentHashCode() * 31 + beat.hashCode()

    override fun toString(): String =
        "TimelineVisualizerFrame(levels=${levels.contentToString()}, beat=$beat)"
}
