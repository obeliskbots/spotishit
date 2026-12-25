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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that token expiry clamping prevents rapid re-fetch storms near expiry. */
class SpotifyTokenProviderTest {
    @Test
    fun aTokenNearOrPastItsExpiryIsStillUsedForAWhile() {
        val now = 1_795_800_000_000L
        // A token with 45 seconds remaining (inside the 60s refresh margin) is clamped so the
        // client reuses it for at least 30s instead of re-fetching on every request.
        val nearExpiry = SpotifyTokenProvider.lifetimeMs(now + 45_000L, now)
        assertTrue("the end must remain outside the 60s refresh margin", nearExpiry - 60_000L >= 30_000L)

        // An already-expired or zero timestamp is clamped the same way.
        assertEquals(90_000L, SpotifyTokenProvider.lifetimeMs(0L, now))

        // A normal one-hour token keeps its server-reported expiry unchanged.
        assertEquals(3_600_000L, SpotifyTokenProvider.lifetimeMs(now + 3_600_000L, now))
    }

    @Test
    fun aWrongDateNeverKeepsATokenLongerThanItLasts() {
        val now = 1_795_800_000_000L
        val years = 4L * 365 * 24 * 3_600_000L
        assertEquals("the device is four years behind", 3_600_000L, SpotifyTokenProvider.lifetimeMs(now + 3_600_000L, now - years))
        assertEquals("the device is four years ahead", 90_000L, SpotifyTokenProvider.lifetimeMs(now + 3_600_000L, now + years))
    }
}
