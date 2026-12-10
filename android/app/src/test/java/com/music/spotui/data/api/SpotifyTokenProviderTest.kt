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
    fun effectiveExpiryClampsNearExpiryAndExpiredTokensToReuseWindow() {
        val now = 1_795_800_000_000L
        // A token with 45 seconds remaining (inside the 60s refresh margin) is clamped so the
        // client reuses it for at least 30s instead of re-fetching on every request.
        val nearExpiry = SpotifyTokenProvider.effectiveExpiryMs(now + 45_000L, now)
        assertTrue("effective expiry must remain outside 60s refresh margin", nearExpiry - 60_000L >= now + 30_000L)

        // An already-expired or zero timestamp is clamped the same way.
        val zeroExpiry = SpotifyTokenProvider.effectiveExpiryMs(0L, now)
        assertEquals(now + 90_000L, zeroExpiry)

        // A normal one-hour token keeps its server-reported expiry unchanged.
        val normalExpiry = now + 3_600_000L
        assertEquals(normalExpiry, SpotifyTokenProvider.effectiveExpiryMs(normalExpiry, now))
    }
}
