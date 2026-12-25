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

package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Counts what one change of song asks of four extensions: two that work, one that waits out a rate
 * limit and one that the listener switched off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongChangeRequestsTest {
    private val capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
        PluginContract.Capability.CAP_MEDIA_STREAM or PluginContract.Capability.CAP_PREFETCH
    private val plugins = listOf("first", "resting", "second", "off").map {
        TestPluginFixtures.discoveredPlugin(pluginId = "plugin.$it", capabilities = capabilities).copy(apiVersion = 2)
    }
    private val looked = ConcurrentHashMap<String, Int>()
    private val binders = plugins.associate { plugin ->
        plugin.pluginId to ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            extraCapabilities = PluginContract.Capability.CAP_PREFETCH,
            matchResultOverride = {
                looked.merge(plugin.pluginId, 1, Int::plus)
                MatchResult(matched = true, confidence = 100)
            },
        )
    }

    private fun track(name: String) = TrackDescriptor(
        name, title = name, spotifyTrackId = name.padEnd(22, 'x'), preferredQuality = PluginContract.Quality.LOSSLESS,
    )

    /** Lookups and offers that reached each extension since the last call. */
    private fun asked(): Map<String, Int> = plugins.associate { plugin ->
        val offers = binders.getValue(plugin.pluginId).receivedPrefetchHints
        val count = (looked.remove(plugin.pluginId) ?: 0) + offers.size
        offers.clear()
        plugin.pluginId.removePrefix("plugin.") to count
    }

    @Test
    fun aChangeOfSongAsksNoSourceThatRestsOrIsSwitchedOff() = runBlocking {
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            for (plugin in plugins) approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector().apply {
            for (plugin in plugins) register(plugin.componentName) { FakeServiceBindingHandle(binders.getValue(plugin.pluginId)) }
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        for (tier in listOf(PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIGH)) {
            ordering.setLineup(ProviderCapability.STREAM, listOf("plugin.first", "plugin.resting", "plugin.second"), listOf("plugin.off"), tier)
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering)
            val dispatcher = PluginDispatcher(registry, manager, trust, catalog, conditions, sourceTimings = SourceTimings(null))
            registry.recordRateLimitCooldown("plugin.resting", 600_000L)

            // A song in the middle of a queue: it is the listener's tap, the next one is made ready.
            assertTrue(dispatcher.resolvePlayback(track("now"), interactiveTap = true, enrichIdentity = false).getOrNull() != null)
            assertEquals("the song", mapOf("first" to 1, "resting" to 0, "second" to 0, "off" to 0), asked())
            dispatcher.dispatchPrefetch(listOf(track("next")), urgent = true, sourceContext = PluginDispatcher.QUEUE_NEXT, enrichIdentity = false)
            assertEquals("the offer of the next song", mapOf("first" to 1, "resting" to 0, "second" to 1, "off" to 0), asked())
            dispatcher.resolvePlayback(track("next"), interactiveTap = false, upNext = true, enrichIdentity = false)
            assertEquals("its stream", mapOf("first" to 1, "resting" to 0, "second" to 0, "off" to 0), asked())
        }
        fanOut.close()
    }
}
