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
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.ui.plugins.ProviderOrderScope
import com.music.spotui.ui.plugins.ProviderOrderStateHolder
import com.music.spotui.ui.plugins.testCatalog
import com.music.spotui.ui.plugins.testOrdering
import com.music.spotui.ui.plugins.testPlugin
import com.music.spotui.ui.plugins.testTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the mapping from Settings values to host tiers and provider IDs, and checks that the
 * Playback order shown on the Extensions screen equals the order the host dispatches for each tier.
 */
class PluginRoutesTest {

    @Test
    fun spotifyLinksStillOpenAndRetiredLinksAreRejected() {
        val trackId = "0123456789ABCDEFGHIJKL"
        val spotify = LinkPolicy.parse("https://open.spotify.com/track/$trackId")
        assertEquals("track", spotify?.kind)
        assertEquals(trackId, spotify?.id)
        assertNull(LinkPolicy.parse("https://music.octavestreaming.com/?discord=ok"))
        assertNull(LinkPolicy.parse("octave://discord-link?status=ok"))
    }

    @Test
    fun streamQualityMapsToDispatchTier() {
        assertEquals(PluginContract.Quality.DATA_SAVER, PluginRoutes.tierFor(StreamQuality.LOW))
        assertEquals(PluginContract.Quality.HIGH, PluginRoutes.tierFor(StreamQuality.NORMAL))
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
    fun playbackOrderShownToTheUserIsTheOrderTheHostDispatches() {
        val mono = testPlugin(id = ProviderDefaults.MONOCHROME_ID, cert = "bb22")
        val youtube = testPlugin(id = ProviderDefaults.YOUTUBE_ID, cert = "cc33")
        val retired = testPlugin(id = ProviderDefaults.RETIRED_OCTAVE_ID, cert = "dd44")
        val catalog = testCatalog(retired, mono, youtube)
        assertNull(catalog.findById(retired.pluginId))
        val trust = testTrust().apply {
            approvePlugin(mono.packageName, mono.signingCertSha256, mono.capabilities)
            approvePlugin(youtube.packageName, youtube.signingCertSha256, youtube.capabilities)
        }
        val ordering = testOrdering().apply {
            setProviderOrder(
                ProviderCapability.STREAM,
                listOf(retired.pluginId, mono.pluginId, ProviderDefaults.DIRECT_ID, youtube.pluginId),
                PluginContract.Quality.LOSSLESS,
            )
        }
        val holder = ProviderOrderStateHolder(catalog, trust, ordering)
        val direct = object : BuiltInProvider {
            override val providerId: String = ProviderDefaults.DIRECT_ID
            override val displayName: String = "Direct (built in)"
            override val capabilities: Set<ProviderCapability> =
                setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        }
        val registry = ProviderRegistry(catalog, trust, ordering, listOf(direct))

        for (tier in listOf(
            PluginContract.Quality.DATA_SAVER,
            PluginContract.Quality.HIGH,
            PluginContract.Quality.LOSSLESS,
            PluginContract.Quality.HIRES,
            PluginContract.Quality.ATMOS,
        )) {
            holder.setTier(ProviderOrderScope.PLAYBACK, tier)
            val shown = holder.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId }
            val dispatched = registry.getOrderedProviders(ProviderCapability.STREAM, tier).map { it.id }
            assertEquals("playback order at tier $tier", dispatched, shown)
        }

        // Standard tiers try Direct first; Lossless tries Monochrome first, then Direct.
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.HIGH)
        assertEquals(ProviderDefaults.DIRECT_ID, holder.list(ProviderOrderScope.PLAYBACK).firstProviderId)
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.LOSSLESS)
        assertEquals(ProviderDefaults.MONOCHROME_ID, holder.list(ProviderOrderScope.PLAYBACK).firstProviderId)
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
