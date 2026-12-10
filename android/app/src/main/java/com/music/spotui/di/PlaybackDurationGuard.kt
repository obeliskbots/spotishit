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

package com.music.spotui.di

import kotlin.math.abs
import kotlin.math.max

/**
 * Chooses which of two duration reports to trust.
 *
 * The player-reported duration is used only when it agrees with the expected duration from
 * the track metadata. Agreement means the two differ by no more than the larger of five
 * seconds and ten percent of the expected duration.
 */
object PlaybackDurationGuard {
    private const val MIN_TOLERANCE_MS = 5_000L

    /**
     * Returns the authoritative duration in milliseconds.
     *
     * Negative inputs are clamped to zero. If the expected duration is zero, the reported value is
     * returned. If the reported value is zero, the expected value is returned. Otherwise the reported
     * value is returned when it agrees with the expected value, and the expected value when it does not.
     */
    fun authoritative(reportedMs: Long, expectedMs: Long): Long {
        val reported = reportedMs.coerceAtLeast(0L)
        val expected = expectedMs.coerceAtLeast(0L)
        if (expected == 0L) return reported
        if (reported == 0L) return expected
        val tolerance = max(MIN_TOLERANCE_MS, expected / 10)
        return if (abs(reported - expected) > tolerance) expected else reported
    }
}
