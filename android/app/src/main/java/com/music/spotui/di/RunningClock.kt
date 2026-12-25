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

import android.os.SystemClock

/**
 * A clock for a loop that reads it a few times a second: time in which the process stood still is
 * left out. Android stops a hidden process at times, and a song that was being started then would
 * otherwise be given up as too slow in the moment the process goes on. Each reading must come
 * within [LONGEST_STEP_MS] of the one before it to be counted in full.
 */
internal class RunningClock(private val read: () -> Long = SystemClock::elapsedRealtime) {
    private var last = read()
    private var stoodStillMs = 0L

    /** The time of [SystemClock.elapsedRealtime] without the stretches in which the loop did not run. */
    fun now(): Long {
        val time = read()
        stoodStillMs += (time - last - LONGEST_STEP_MS).coerceAtLeast(0L)
        last = time
        return time - stoodStillMs
    }

    private companion object {
        const val LONGEST_STEP_MS = 2_000L
    }
}
