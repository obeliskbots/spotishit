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

import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies when Direct's persistent playback cache is consulted ahead of remote extensions.
 */
class DirectCacheRoutingTest {

    @Test
    fun usesADirectCopyAheadOfRemoteLookupsAtAnyQualityTier() {
        assertTrue(
            shouldUseDirectCacheAheadOfExtensions(
                pin = PluginRoutes.Pin.None,
                directExcluded = false,
                preferredCacheReady = false,
            ),
        )
    }

    @Test
    fun respectsReadyPreferredAudioAndExplicitPins() {
        assertFalse(
            shouldUseDirectCacheAheadOfExtensions(
                pin = PluginRoutes.Pin.None,
                directExcluded = false,
                preferredCacheReady = true,
            ),
        )
        assertTrue(
            shouldUseDirectCacheAheadOfExtensions(
                pin = PluginRoutes.Pin.Host(ProviderDefaults.DIRECT_ID),
                directExcluded = false,
                preferredCacheReady = true,
            ),
        )
        assertFalse(
            shouldUseDirectCacheAheadOfExtensions(
                pin = PluginRoutes.Pin.Host(ProviderDefaults.MONOCHROME_ID),
                directExcluded = false,
                preferredCacheReady = false,
            ),
        )
        assertFalse(
            shouldUseDirectCacheAheadOfExtensions(
                pin = PluginRoutes.Pin.None,
                directExcluded = true,
                preferredCacheReady = false,
            ),
        )
    }

    @Test
    fun canonicalPluginTrackKeyNormalizesScreenSpecificSuffixes() {
        val bare = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1"
        val liked = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1|hymn for the weekend - sped up + reverb pearl"
        org.junit.Assert.assertEquals(bare, canonicalPluginTrackKey(bare))
        org.junit.Assert.assertEquals(bare, canonicalPluginTrackKey(liked))
        org.junit.Assert.assertEquals("episode:abc", canonicalPluginTrackKey("episode:abc"))
    }
}
