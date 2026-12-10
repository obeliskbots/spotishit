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
 * Decides whether a position reported by the native player may update the playback clock.
 *
 * A native position is accepted unless the authoritative bridge report is for the same item as
 * the expected one, was observed no later than now, and is still fresh.
 */
object PlaybackClockAuthority {

    /**
     * Returns true when the native position may be used.
     *
     * The position is accepted when [expectedItemKey] is blank, when the bridge reports a different
     * item, when [authoritativeBridgeObservedAtMs] is not positive, when it lies in the future, or when
     * it is older than [freshnessMs]. Otherwise the bridge report is authoritative and false is returned.
     */
    fun shouldAcceptNativePosition(
        expectedItemKey: String,
        authoritativeBridgeItemKey: String,
        authoritativeBridgeObservedAtMs: Long,
        nowMs: Long,
        freshnessMs: Long,
    ): Boolean {
        if (expectedItemKey.isBlank()) return true
        if (authoritativeBridgeItemKey != expectedItemKey) return true
        if (authoritativeBridgeObservedAtMs <= 0L) return true
        if (nowMs < authoritativeBridgeObservedAtMs) return true
        return nowMs - authoritativeBridgeObservedAtMs > freshnessMs.coerceAtLeast(0L)
    }
}
