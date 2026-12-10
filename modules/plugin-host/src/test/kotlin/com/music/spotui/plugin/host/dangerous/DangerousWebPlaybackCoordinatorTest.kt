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
package com.music.spotui.plugin.host.dangerous

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.dangerous.DangerousWebPlaybackEngine
import com.music.spotui.plugin.api.dangerous.WebPlaybackCoordinator
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DangerousWebPlaybackCoordinatorTest {
    @Test
    fun registeredDangerousEngineBecomesAnOrderedStreamProviderAndUnregisters() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.dangerous.example",
            packageName = "com.music.spotui.plugin.dangerous.example",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = "ExampleEntry",
            dangerousReason = "Embedded playback engine",
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
            grantDangerousMode(plugin.packageName, plugin.signingCertSha256)
        }
        var loaded = false
        val registry = ProviderRegistry(catalog, trust, dangerousModeLoadedProvider = { loaded })
        val delegate = object : WebPlaybackCoordinator {
            override fun registerWebPlaybackEngine(pluginId: String, engine: DangerousWebPlaybackEngine) = Unit
            override fun unregisterWebPlaybackEngine(pluginId: String) = Unit
            override fun reportWebPlaybackState(snapshot: PlaybackSnapshot) = Unit
            override fun reportWebPlaybackUnavailable(spotishitTrackId: String, reason: String) = Unit
            override fun lookupTrackIdForUri(spotishitTrackId: String): String? = null
        }
        var played = false
        val engine = object : DangerousWebPlaybackEngine {
            override fun playTrack(track: TrackDescriptor, positionMs: Long, contextUri: String?): Boolean {
                played = track.spotifyTrackId == "spotify-track"
                return played
            }
            override fun pause() = Unit
            override fun resume() = Unit
            override fun seekTo(positionMs: Long) = Unit
            override fun abandonPlayback(pauseEngine: Boolean) = Unit
            override fun canAcceptPlaybackRequest() = true
        }
        val coordinator = DangerousWebPlaybackCoordinator(delegate, catalog, registry)

        assertTrue(registry.getOrderedProviders(ProviderCapability.STREAM).isEmpty())
        loaded = true
        assertTrue(registry.getOrderedProviders(ProviderCapability.DOWNLOAD).single() is ProviderCandidate.External)
        coordinator.registerWebPlaybackEngine(plugin.pluginId, engine)
        val candidate = registry.getOrderedProviders(ProviderCapability.STREAM).single() as ProviderCandidate.BuiltIn
        val claimed = candidate.provider.claimPlayback(TrackDescriptor("row", spotifyTrackId = "spotify-track"))
        assertEquals(PlaybackClaim(plugin.pluginId), (claimed as PluginHostResult.Success).value)
        assertTrue(played)

        coordinator.unregisterWebPlaybackEngine(plugin.pluginId)
        loaded = false
        assertTrue(registry.getOrderedProviders(ProviderCapability.STREAM).isEmpty())
    }
}
