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

import android.os.SystemClock

/**
 * The steps of the moving backdrop of Now Playing. A display frame costs the phone about the same
 * however little changes in it, so a decoration over the backdrop is drawn in the frame of its next
 * step and not in one of its own.
 */
object BackdropSteps {
    /** When the backdrop is drawn next, in uptime milliseconds. It is drawn on a thread of its own on some phones. */
    @Volatile
    private var nextAt = 0L

    /** Told whenever the backdrop asks for its next step, at [uptimeMs]. */
    @JvmStatic
    fun next(uptimeMs: Long) {
        nextAt = uptimeMs
    }

    /** While the backdrop moves, rests until its next step, unless it takes one right now. */
    suspend fun awaitNext() {
        val wait = untilStep(SystemClock.uptimeMillis())
        if (wait > 0L) rest(wait)
    }

    /**
     * The milliseconds from [now], which lies on or shortly after a step of the shared clock, until the
     * backdrop is drawn. It takes one or two steps of that clock at a time, so when its next one is
     * two away or has passed long ago, it was drawn just now or rests.
     */
    internal fun untilStep(now: Long): Long {
        val wait = nextAt - now
        return if (wait in 1L..FRAME_STEP_MS) wait else 0L
    }
}
