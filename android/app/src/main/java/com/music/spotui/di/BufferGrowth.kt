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

/**
 * Notices whether audio still arrives for a player that waits for it, so that a slow connection
 * is not taken for a broken one. Used on one thread.
 */
internal class BufferGrowth(startedAt: Long) {
    private var end = -1L
    private var grewAt = startedAt

    /** Takes [bufferedMs], the end of the buffered audio, and returns how long ago it last moved forward. */
    fun sinceGrowth(now: Long, bufferedMs: Long): Long {
        // The first value, and a smaller one after another stream was opened, are starting points.
        if (end in 0 until bufferedMs) grewAt = now
        end = bufferedMs.coerceAtLeast(0L)
        return now - grewAt
    }

    companion object {
        /** A start is given more time while its last audio arrived within this time. */
        const val ARRIVING_MS = 2_000L
        private const val REBUFFER_LIMIT_MS = 12_000L
        private const val REBUFFER_SILENCE_MS = 7_000L
        private const val REBUFFER_MOST_MS = 60_000L

        /** Whether a song that ran out of audio [elapsedMs] ago has failed, when the last audio arrived [sinceGrowthMs] ago. */
        fun rebufferFailed(elapsedMs: Long, sinceGrowthMs: Long): Boolean =
            elapsedMs >= REBUFFER_MOST_MS || elapsedMs >= REBUFFER_LIMIT_MS && sinceGrowthMs >= REBUFFER_SILENCE_MS
    }
}
