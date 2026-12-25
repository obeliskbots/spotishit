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
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks that a match which names another recording leaves the song to the next source. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtherRecordingTest {

    private val plugin = TestPluginFixtures.discoveredPlugin(pluginId = ProviderDefaults.YOUTUBE_ID, displayName = "Searching Source")

    @Test
    fun anotherVoiceIsLeftToTheNextSource() {
        assertEquals(ProviderDefaults.DIRECT_ID, servedBy(match("How Sweet (Male Ver.)", "NewJeans")))
        assertEquals(ProviderDefaults.DIRECT_ID, servedBy(match("How Sweet", "Somebody Else")))
    }

    @Test
    fun theRecordingItselfPlays() {
        assertEquals(plugin.pluginId, servedBy(match("NewJeans - How Sweet (Official Audio)", "HYBE LABELS")))
        assertEquals(plugin.pluginId, servedBy(MatchResult(matched = true, providerTrackId = "asset")))
    }

    @Test
    fun whatTheListenerChosePlays() {
        val cover = match("How Sweet (Male Ver.)", "NewJeans")
        assertEquals(plugin.pluginId, servedBy(cover, pinnedTo = plugin.pluginId))
        assertEquals(plugin.pluginId, servedBy(cover.copy(displayLabel = "Alternative (YouTube)")))
    }

    private fun match(title: String, artist: String) =
        MatchResult(matched = true, providerTrackId = "asset", matchedTitle = title, matchedArtists = listOf(artist), displayLabel = "YouTube")

    /** The source that plays "How Sweet" when the extension, first in the order, reports [match]. */
    private fun servedBy(match: MatchResult, pinnedTo: String? = null): String? = runBlocking {
        val direct = object : BuiltInProvider {
            override val providerId: String = ProviderDefaults.DIRECT_ID
            override val displayName: String = "Direct"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim> =
                PluginHostResult.Success(PlaybackClaim(providerId))
        }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, listOf(plugin.pluginId, direct.providerId), qualityTier = PluginContract.Quality.HIGH)
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val fixture = ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId, matchResultOverride = { match })
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(direct))
            val result = PluginDispatcher(registry, manager, trust, catalog, conditions).resolvePlayback(
                TrackDescriptor(
                    spotishitTrackId = "spotify:track:38tXZcL1gZRfbqfOG0VMTH",
                    spotifyTrackId = "38tXZcL1gZRfbqfOG0VMTH",
                    title = "How Sweet",
                    artists = listOf("NewJeans"),
                    preferredQuality = PluginContract.Quality.HIGH,
                ),
                interactiveTap = true,
                pinnedProviderId = pinnedTo,
                enrichIdentity = false,
            )
            (result as? PluginHostResult.Success)?.value?.providerId
        }
    }
}
