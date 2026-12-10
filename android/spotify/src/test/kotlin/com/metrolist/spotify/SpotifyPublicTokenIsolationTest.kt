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

package com.metrolist.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Verifies that [Spotify.publicAccessToken] remains isolated from primary account auth state. */
class SpotifyPublicTokenIsolationTest {

    @Test
    fun settingPublicAccessTokenDoesNotNotifyHooksOrMarkAuthenticated() {
        val originalHooks = Spotify.hooks
        val originalPrimary = Spotify.accessToken
        val originalPublic = Spotify.publicAccessToken
        val notifications = AtomicInteger(0)
        try {
            Spotify.hooks = object : SpotifyHooks {
                override fun accessTokenChanged() {
                    notifications.incrementAndGet()
                }
            }
            Spotify.accessToken = null
            notifications.set(0)

            Spotify.publicAccessToken = "anon-token-value"

            assertEquals(0, notifications.get())
            assertFalse(Spotify.isAuthenticated())
            assertEquals("anon-token-value", Spotify.publicAccessToken)
            assertNull(Spotify.accessToken)
        } finally {
            Spotify.hooks = SpotifyHooks.None
            Spotify.accessToken = originalPrimary
            Spotify.publicAccessToken = originalPublic
            Spotify.hooks = originalHooks
        }
    }
}
