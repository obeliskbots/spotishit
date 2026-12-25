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

package com.music.spotui.data.api

import android.os.SystemClock

/**
 * The growing pauses between requests to a server that fails: [pausesMs] after the first failure,
 * the second and so on, of which the last one repeats. Any thread.
 */
internal class RetryPause(private val pausesMs: LongArray, private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var failures = 0
    private var until = 0L

    /** Whether the pause after the last failure still runs. */
    @Synchronized
    fun running(): Boolean = failures > 0 && now() < until

    /** Whether the last request failed, also once its pause has passed. */
    @Synchronized
    fun failing(): Boolean = failures > 0

    /** A request failed: the next pause begins. Returns its length. */
    @Synchronized
    fun failed(): Long {
        val pause = pausesMs[failures.coerceAtMost(pausesMs.lastIndex)]
        until = now() + pause
        failures++
        return pause
    }

    /** A request was answered, or the next one is wanted at once. */
    @Synchronized
    fun over() {
        failures = 0
    }
}
