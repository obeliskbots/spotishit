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

package com.music.spotui.connect.core

/**
 * Keeps account states in the order the service wrote them. An update that arrives while a
 * request is on its way is read only after the answer, though the answer is newer.
 */
class StateOrder {
    private var newestMs = 0L
    private var newestAtMs = 0L

    /**
     * Whether the state written at [serverTimeMs] (0 when not known) is to be applied at [nowMs],
     * on this phone's running clock. A state is outdated only for a short time after the newer
     * one, so a service clock that was set back does not stop updates.
     */
    @Synchronized
    fun accept(serverTimeMs: Long, nowMs: Long): Boolean {
        if (serverTimeMs <= 0L) return true
        if (newestMs - serverTimeMs > CLOCK_SLACK_MS && nowMs - newestAtMs < WINDOW_MS) return false
        newestMs = serverTimeMs
        newestAtMs = nowMs
        return true
    }

    private companion object {
        /** Servers of the service can differ this much in their clocks. */
        const val CLOCK_SLACK_MS = 250L
        const val WINDOW_MS = 10_000L
    }
}
