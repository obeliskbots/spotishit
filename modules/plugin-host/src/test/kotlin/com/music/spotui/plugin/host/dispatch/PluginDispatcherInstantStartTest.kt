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
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.HostTimeoutConfig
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies that an unpinned tap does not wait on a slow, uncached in-process extension when a
 * later extension can start the song sooner, and that pins and quick answers keep the order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginDispatcherInstantStartTest {

    private val track = TrackDescriptor(
        spotishitTrackId = "spotify:track:1aPqexHVW20OTamBHdWWVL",
        spotifyTrackId = "1aPqexHVW20OTamBHdWWVL",
        title = "Undress Rehearsal",
        preferredQuality = PluginContract.Quality.HIGH,
    )

    /** An in-process extension whose lookup takes [lookupMs] and then succeeds. */
    private class SlowExtension(private val lookupMs: Long) : BuiltInProvider {
        val lookups = AtomicInteger(0)
        override val providerId: String = "orpheon.test.slow"
        override val displayName: String = "Slow Extension"
        override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
        override val defaultPriority: Int = 0
        override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> =
            PluginHostResult.Success(MatchResult(matched = true, confidence = 100))
        override suspend fun resolveStream(
            track: TrackDescriptor,
            previousMatch: MatchResult?,
        ): PluginHostResult<StreamResult> {
            lookups.incrementAndGet()
            delay(lookupMs)
            return PluginHostResult.Success(
                StreamResult(
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/slow.flac",
                ),
            )
        }
    }

    private fun <T> withDispatcher(
        builtIn: SlowExtension,
        config: HostTimeoutConfig,
        providerId: String = ProviderDefaults.NOTEBURNER_ID,
        fixture: ExampleTonePluginFixtureBinder = ExampleTonePluginFixtureBinder(pluginId = providerId),
        block: suspend (PluginDispatcher, String) -> T,
    ): T = runBlocking {
        val extPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = providerId,
            displayName = "External Source",
        )
        val direct = object : BuiltInProvider {
            override val providerId: String = ProviderDefaults.DIRECT_ID
            override val displayName: String = "Direct"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim> =
                PluginHostResult.Success(PlaybackClaim(providerId))
        }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(extPlugin.packageName, extPlugin.signingCertSha256, extPlugin.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(
                ProviderCapability.STREAM,
                listOf(builtIn.providerId, extPlugin.pluginId, direct.providerId),
                qualityTier = PluginContract.Quality.HIGH,
            )
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(extPlugin))).apply { refresh() }
        val connector = FakePluginServiceConnector().apply {
            register(extPlugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        PluginBindingManager(
            connector,
            trust,
            PlaybackObserverFanOut(),
            conditions,
            mainThreadGuard = MainThreadGuard { false },
        ).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(builtIn, direct))
            val dispatcher = PluginDispatcher(registry, manager, trust, catalog, conditions, timeoutConfig = config)
            block(dispatcher, extPlugin.pluginId)
        }
    }

    private val cachedCopy = StreamResult(
        transportType = PluginContract.TransportType.URL,
        streamUrl = "https://example.invalid/cached.ogg",
    )

    @Test
    fun cacheOnlyPlaybackUsesLocalAudioAndHonorsAPinOnACacheMiss() {
        val slow = SlowExtension(0L)
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = ProviderDefaults.NOTEBURNER_ID,
            matchResultOverride = { error("Cache-only playback must not match remotely") },
            streamResultOverride = { _, _ -> error("Cache-only playback must not resolve remotely") },
        )
        withDispatcher(slow, HostTimeoutConfig(), fixture = fixture) { dispatcher, externalId ->
            val lookup: (String, TrackDescriptor) -> StreamResult? = { id, _ -> cachedCopy.takeIf { id == externalId } }
            val result = dispatcher.resolveCachedPlayback(track, null, emptySet(), lookup)
            assertEquals(externalId, result?.providerId)
            assertEquals(cachedCopy, result?.streamResult)
            assertTrue(result?.fromPlaybackCache == true)
            assertNull(dispatcher.resolveCachedPlayback(track, slow.providerId, emptySet(), lookup))
            assertEquals(0, slow.lookups.get())
        }
    }

    @Test
    fun aWrongRecordingCannotStartFromCachedBytesUnlessPinned() {
        val slow = SlowExtension(0L)
        withDispatcher(slow, HostTimeoutConfig()) { dispatcher, externalId ->
            dispatcher.reportWrongTrack(externalId, track)
            val result = dispatcher.resolvePlayback(
                track,
                excludedProviderIds = setOf(slow.providerId),
                cachedStream = { id, _ -> cachedCopy.takeIf { id == externalId } },
            )
            assertEquals(ProviderDefaults.DIRECT_ID, (result as PluginHostResult.Success).value.providerId)
            val pinned = dispatcher.resolvePlayback(
                track,
                pinnedProviderId = externalId,
                cachedStream = { id, _ -> cachedCopy.takeIf { id == externalId } },
            )
            assertEquals(cachedCopy, (pinned as PluginHostResult.Success).value.streamResult)
        }
    }

    @Test
    fun aCachedLaterExtensionPlaysWhileTheSlowLookupContinues() {
        val slow = SlowExtension(lookupMs = 3_000L)
        withDispatcher(slow, HostTimeoutConfig(instantFallbackGraceMs = 100L)) { dispatcher, externalId ->
            val started = System.nanoTime()
            val result = dispatcher.resolvePlayback(
                track,
                interactiveTap = true,
                enrichIdentity = false,
                cachedStream = { id, _ -> if (id == externalId) cachedCopy else null },
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertTrue(result is PluginHostResult.Success)
            assertEquals(externalId, (result as PluginHostResult.Success).value.providerId)
            assertTrue("took $elapsedMs ms", elapsedMs < 1_500L)
            assertEquals(1, slow.lookups.get())
        }
    }

    @Test
    fun aQuickAnswerWithinTheGraceKeepsTheOrder() {
        val quick = SlowExtension(lookupMs = 10L)
        withDispatcher(quick, HostTimeoutConfig(instantFallbackGraceMs = 500L)) { dispatcher, externalId ->
            val result = dispatcher.resolvePlayback(
                track,
                interactiveTap = true,
                enrichIdentity = false,
                cachedStream = { id, _ -> if (id == externalId) cachedCopy else null },
            )
            assertTrue(result is PluginHostResult.Success)
            assertEquals(quick.providerId, (result as PluginHostResult.Success).value.providerId)
        }
    }

    @Test
    fun aPinnedTrackWaitsForItsProvider() {
        val slow = SlowExtension(lookupMs = 100L)
        withDispatcher(slow, HostTimeoutConfig(instantFallbackGraceMs = 50L, coldHedgeDelayMs = 50L)) { dispatcher, externalId ->
            val result = dispatcher.resolvePlayback(
                track,
                interactiveTap = true,
                pinnedProviderId = slow.providerId,
                enrichIdentity = false,
                cachedStream = { id, _ -> if (id == externalId) cachedCopy else null },
            )
            assertTrue(result is PluginHostResult.Success)
            assertEquals(slow.providerId, (result as PluginHostResult.Success).value.providerId)
        }
    }

    @Test
    fun aColdTapAsksTheNextExternalExtensionAfterTheHedgeDelay() {
        val slow = SlowExtension(lookupMs = 5_000L)
        withDispatcher(slow, HostTimeoutConfig(coldHedgeDelayMs = 75L)) { dispatcher, externalId ->
            val started = System.nanoTime()
            val result = dispatcher.resolvePlayback(track, interactiveTap = true, enrichIdentity = false)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertTrue(result is PluginHostResult.Success)
            assertEquals(externalId, (result as PluginHostResult.Success).value.providerId)
            assertTrue("took $elapsedMs ms", elapsedMs < 4_000L)
        }
    }

    @Test
    fun withTheFeatureOffTheTapWaitsInOrder() {
        val slow = SlowExtension(lookupMs = 50L)
        withDispatcher(slow, HostTimeoutConfig()) { dispatcher, externalId ->
            val result = dispatcher.resolvePlayback(
                track,
                interactiveTap = true,
                enrichIdentity = false,
                cachedStream = { id, _ -> if (id == externalId) cachedCopy else null },
            )
            assertTrue(result is PluginHostResult.Success)
            assertEquals(slow.providerId, (result as PluginHostResult.Success).value.providerId)
        }
    }
}
