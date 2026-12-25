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
package com.music.spotui.stream

import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.registry.ProviderDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers the mapping from Settings values to host tiers and provider IDs. */
class PluginRoutesTest {

    @Test
    fun spotifyLinksOpen() {
        val trackId = "0123456789ABCDEFGHIJKL"
        val spotify = LinkPolicy.parse("https://open.spotify.com/track/$trackId")
        assertEquals("track", spotify?.kind)
        assertEquals(trackId, spotify?.id)
        assertEquals("episode", LinkPolicy.parse("https://open.spotify.com/episode/$trackId?si=1")?.kind)
        assertNull(LinkPolicy.parse("https://open.spotify.com/user/$trackId"))
        val older = LinkPolicy.parse("https://open.spotify.com/user/someone/playlist/$trackId")
        assertEquals("playlist" to trackId, older?.kind to older?.id)
        assertEquals("liked", LinkPolicy.parse("https://open.spotify.com/collection/tracks")?.kind)
    }

    @Test
    fun episodeLinksCarryTheirMoment() {
        val episode = "https://open.spotify.com/episode/0123456789ABCDEFGHIJKL"
        fun startOf(link: String) = LinkPolicy.parse(link)?.startMs
        assertEquals(754_000L, startOf("$episode?si=1a2b&t=754"))
        assertEquals(754_000L, startOf("$episode?t=754&si=1a2b"))
        assertEquals(0L, startOf(episode))
        assertEquals(0L, startOf("$episode?si=1a2b"))
        assertEquals(0L, startOf("$episode?t=soon"))
        assertEquals(0L, startOf("https://open.spotify.com/track/0123456789ABCDEFGHIJKL?t=30"))
    }

    @Test
    fun searchLinksCarryTheirText() {
        fun textOf(link: String) = LinkPolicy.parse(link)?.also { assertEquals("search", it.kind) }?.id
        assertEquals("daft punk", textOf("https://open.spotify.com/search/daft%20punk"))
        assertEquals("AC/DC", textOf("https://open.spotify.com/search/AC%2FDC/tracks"))
        assertEquals("C++ \u00e9t\u00e9", textOf("https://open.spotify.com/intl-de/search/C++%20%C3%A9t%C3%A9?si=1"))
        assertEquals("", textOf("https://open.spotify.com/search"))
    }

    @Test
    fun streamQualityMapsToDispatchTier() {
        assertEquals(PluginContract.Quality.DATA_SAVER, PluginRoutes.tierFor(StreamQuality.LOW))
        assertEquals(PluginContract.Quality.DATA_SAVER, PluginRoutes.tierFor(StreamQuality.NORMAL))
        assertEquals(PluginContract.Quality.HIGH, PluginRoutes.tierFor(StreamQuality.HIGH))
        assertEquals(PluginContract.Quality.LOSSLESS, PluginRoutes.tierFor(StreamQuality.LOSSLESS))
    }

    @Test
    fun sourceSwitchKindsMapToStableProviderIds() {
        assertEquals(ProviderDefaults.MONOCHROME_ID, PluginRoutes.providerIdFor(Tune.MONOCHROME))
        assertEquals(ProviderDefaults.DIRECT_ID, PluginRoutes.providerIdFor(Tune.DIRECT))
        assertEquals(ProviderDefaults.NOTEBURNER_ID, PluginRoutes.providerIdFor(Tune.NOTEBURNER))
        assertEquals(Tune.MONOCHROME, PluginRoutes.kindFor(ProviderDefaults.MONOCHROME_ID))
        assertEquals(Tune.NOTEBURNER, PluginRoutes.kindFor(ProviderDefaults.NOTEBURNER_ID))
        assertNull(PluginRoutes.kindFor("plugin.unknown"))
    }

    @Test
    fun cachedExtensionsRespectTheDirectPositionInThePlaybackOrder() {
        val rows = listOf(
            PluginRoutes.SourceRow(ProviderDefaults.MONOCHROME_ID, Tune.MONOCHROME, "Monochrome", builtIn = false),
            PluginRoutes.SourceRow(ProviderDefaults.NOTEBURNER_ID, Tune.NOTEBURNER, "NoteBurner", builtIn = false),
            PluginRoutes.SourceRow(ProviderDefaults.DIRECT_ID, Tune.DIRECT, "Direct", builtIn = true),
            PluginRoutes.SourceRow(ProviderDefaults.YOUTUBE_ID, ProviderDefaults.YOUTUBE_ID, "YouTube", builtIn = false),
        )
        assertEquals(rows.take(2), PluginRoutes.beforeDirect(rows, emptySet()))
        assertEquals(rows.filterNot { it.builtIn }, PluginRoutes.beforeDirect(rows, setOf(ProviderDefaults.DIRECT_ID)))
        assertTrue(PluginRoutes.noteBurnerBeforeDirect(rows, emptySet()))
        assertFalse(PluginRoutes.noteBurnerBeforeDirect(rows.reversed(), emptySet()))
        assertFalse(PluginRoutes.noteBurnerBeforeDirect(rows, setOf(ProviderDefaults.NOTEBURNER_ID)))
        assertFalse(PluginRoutes.noteBurnerBeforeDirect(rows, setOf(ProviderDefaults.DIRECT_ID)))
    }
}
