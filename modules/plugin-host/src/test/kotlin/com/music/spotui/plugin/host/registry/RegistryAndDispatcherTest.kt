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
package com.music.spotui.plugin.host.registry

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.dispatch.DispatcherEvent
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegistryAndDispatcherTest {

    @Test
    fun ordersByUserPerQualityTierAndCapabilityAndIncludesBuiltInProvider() {
        val pluginA = TestPluginFixtures.discoveredPlugin("plugin.a", displayName = "Plugin A")
        val pluginB = TestPluginFixtures.discoveredPlugin("plugin.b", displayName = "Plugin B")
        val builtIn = object : BuiltInProvider {
            override val providerId: String = "direct"
            override val displayName: String = "Built-in Direct"
            override val capabilities: Set<ProviderCapability> =
                setOf(ProviderCapability.MATCH, ProviderCapability.STREAM)
            override val defaultPriority: Int = 80
        }

        val discoverySource = FakePluginDiscoverySource(listOf(pluginA, pluginB))
        val catalog = PluginCatalog(discoverySource).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(pluginA.packageName, pluginA.signingCertSha256, pluginA.capabilities)
            approvePlugin(pluginB.packageName, pluginB.signingCertSha256, pluginB.capabilities)
        }
        val orderingStore = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        val registry = ProviderRegistry(
            catalog = catalog,
            trustStore = trustStore,
            orderingStore = orderingStore,
            builtInProviders = listOf(builtIn),
        )

        // Default ordering: the standard-tier seed names Direct first; other installed providers
        // follow by defaultPriority=100 and then ID.
        val defaultOrder = registry.getOrderedProviders(ProviderCapability.STREAM).map { it.id }
        assertEquals(listOf("direct", "plugin.a", "plugin.b"), defaultOrder)

        // User configures general stream order and lossless-specific override.
        orderingStore.setProviderOrder(ProviderCapability.STREAM, listOf("direct", "plugin.b", "plugin.a"))
        orderingStore.setProviderOrder(
            ProviderCapability.STREAM,
            listOf("plugin.b", "plugin.a", "direct"),
            qualityTier = PluginContract.Quality.LOSSLESS,
        )

        assertEquals(
            listOf("direct", "plugin.b", "plugin.a"),
            registry.getOrderedProviders(ProviderCapability.STREAM, qualityTier = PluginContract.Quality.HIGH).map { it.id },
        )
        assertEquals(
            listOf("plugin.b", "plugin.a", "direct"),
            registry.getOrderedProviders(ProviderCapability.STREAM, qualityTier = PluginContract.Quality.LOSSLESS).map { it.id },
        )
    }

    /**
     * A source with compressed files only takes no part in the lossless orders, even where an order
     * saved earlier lists it. It is asked there only after every source of the order.
     */
    @Test
    fun aSourceWithoutLosslessQualitiesIsNoPartOfTheLosslessOrder() {
        val standard = TestPluginFixtures.discoveredPlugin("plugin.standard")
            .copy(supportedQualities = listOf(PluginContract.Quality.DATA_SAVER, PluginContract.Quality.HIGH))
        val any = TestPluginFixtures.discoveredPlugin("plugin.any")
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        for (plugin in listOf(standard, any)) trustStore.approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        val orderingStore = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        val registry = ProviderRegistry(
            catalog = PluginCatalog(FakePluginDiscoverySource(listOf(standard, any))).apply { refresh() },
            trustStore = trustStore,
            orderingStore = orderingStore,
        )
        orderingStore.setProviderOrder(ProviderCapability.STREAM, listOf("plugin.standard", "plugin.any"))
        fun asked(tier: String, pinned: String? = null) =
            registry.getOrderedProviders(ProviderCapability.STREAM, qualityTier = tier, pinnedProviderId = pinned).map { it.id }

        assertEquals(listOf("plugin.standard", "plugin.any"), asked(PluginContract.Quality.HIGH))
        assertEquals(listOf("plugin.any"), registry.lineup(ProviderCapability.STREAM, PluginContract.Quality.LOSSLESS).active)
        assertEquals(listOf("plugin.any", "plugin.standard"), asked(PluginContract.Quality.LOSSLESS))
        assertEquals(emptyList<String>(), registry.lineup(ProviderCapability.STREAM, PluginContract.Quality.LOSSLESS).spare)
        // A song that the listener gave to the source plays from it at every quality.
        assertEquals(listOf("plugin.standard"), asked(PluginContract.Quality.LOSSLESS, pinned = "plugin.standard"))
    }

    @Test
    fun refreshAndPrefetchDispatchWithCompleteIdentityAndCurrentHints() = runBlocking {
        val base = TestPluginFixtures.exampleToneDiscovered()
        val prefetch = PluginContract.Capability.CAP_PREFETCH
        val plugin = base.copy(apiVersion = 2, capabilities = base.capabilities or prefetch)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(
            extraCapabilities = prefetch,
            matchResultOverride = { track ->
                assertEquals("USABC2600001", track.isrc)
                assertEquals(2_000L, track.durationMs)
                MatchResult(matched = true)
            },
            streamResultOverride = { track, _ ->
                val forceRefresh = track.extras.getBoolean(PluginContract.ExtraKeys.FORCE_STREAM_REFRESH)
                StreamResult(streamUrl = if (forceRefresh) "https://example.invalid/fresh" else "https://example.invalid/cached")
            },
        )
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions,
            mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(ProviderRegistry(catalog, trust), manager, trust, catalog, conditions,
                metadataResolver = { it.copy(isrc = "USABC2600001", durationMs = 2_000L) },
                prefetchRangeBytes = 512L,
            )
            val track = TrackDescriptor("song")
            assertEquals("https://example.invalid/cached", dispatcher.resolvePlayback(track).getOrNull()?.streamResult?.streamUrl)
            val cached = dispatcher.resolvePlayback(track, enrichIdentity = false, cachedStream = { providerId, request ->
                assertEquals(plugin.pluginId, providerId)
                assertEquals(track.spotishitTrackId, request.spotishitTrackId)
                StreamResult(streamUrl = "https://example.invalid/local-replay")
            })
            assertEquals("https://example.invalid/local-replay", cached.getOrNull()?.streamResult?.streamUrl)
            assertEquals("https://example.invalid/fresh", dispatcher.refreshPlayback(track, plugin.pluginId).getOrNull()?.streamResult?.streamUrl)
            assertFalse(track.extras.getBoolean(PluginContract.ExtraKeys.FORCE_STREAM_REFRESH))
            dispatcher.dispatchPrefetch(listOf(track), urgent = true)
            val hint = fixture.receivedPrefetchHints.single()
            assertEquals("USABC2600001", hint.tracks.single().isrc)
            assertTrue(hint.extras.getBoolean(PluginContract.ExtraKeys.HOST_PRELOAD_ENABLED))
            assertEquals(512L, hint.extras.getLong(PluginContract.ExtraKeys.PREFETCH_RANGE_BYTES))
        }
    }

    @Test
    fun fallsBackAcrossPluginsAndToBuiltInOnErrors() = runBlocking {
        val pluginFail = TestPluginFixtures.discoveredPlugin("plugin.fail", displayName = "Fail Source")
        val pluginOk = TestPluginFixtures.discoveredPlugin("plugin.ok", displayName = "Working Source")

        val builtIn = object : BuiltInProvider {
            override val providerId: String = "direct"
            override val displayName: String = "Built-in Direct"
            override val capabilities: Set<ProviderCapability> =
                setOf(ProviderCapability.MATCH, ProviderCapability.STREAM)

            override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> =
                PluginHostResult.Success(MatchResult(matched = true, providerTrackId = "direct-1"))

            override suspend fun resolveStream(
                track: TrackDescriptor,
                previousMatch: MatchResult?,
            ): PluginHostResult<StreamResult> = PluginHostResult.Success(
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/direct.mp3",
                ),
            )
        }

        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(pluginFail, pluginOk))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(pluginFail.packageName, pluginFail.signingCertSha256, pluginFail.capabilities)
            approvePlugin(pluginOk.packageName, pluginOk.signingCertSha256, pluginOk.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, listOf("plugin.fail", "plugin.ok", "direct"))
        }

        val connector = FakePluginServiceConnector()
        connector.register(pluginFail.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.fail",
                    matchResultOverride = {
                        MatchResult(
                            matched = false,
                            error = PluginError(
                                code = PluginContract.ErrorCode.ERROR_RATE_LIMITED,
                                message = "Slow down",
                                retryAfterMs = 60_000L,
                            ),
                        )
                    },
                ),
            )
        }
        connector.register(pluginOk.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.ok",
                    matchResultOverride = {
                        MatchResult(
                            matched = false,
                            error = PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "Missing"),
                        )
                    },
                ),
            )
        }

        var now = 1_000L
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore, ordering, listOf(builtIn), clockMs = { now })
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)

        try {
            val resolved = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "Test"))
            assertTrue(resolved is PluginHostResult.Success)
            val value = (resolved as PluginHostResult.Success).value
            assertEquals("direct", value.providerId)
            assertTrue(value.isBuiltIn)
            assertEquals(listOf("plugin.fail", "plugin.ok"), value.attempts.map { it.providerId })
            assertTrue(registry.isCoolingDown("plugin.fail"))

            var current = true
            val claim = dispatcher.resolvePlayback(
                TrackDescriptor("new-selection", title = "Replay"),
                isCurrent = { current },
                claimBuiltIn = { provider, request ->
                    assertEquals("direct", provider.providerId)
                    assertEquals("new-selection", request.spotishitTrackId)
                    current = false
                    PluginHostResult.Success(com.music.spotui.plugin.host.registry.PlaybackClaim(provider.providerId))
                },
            ).getOrNull()
            assertTrue(claim?.claimed == true)
            assertEquals(listOf("plugin.ok"), claim?.attempts?.map { it.providerId })

            // Cooldown expires after 60s.
            now += 61_000L
            assertFalse(registry.isCoolingDown("plugin.fail"))
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun rateLimitCooldownPersistsAndHoldsBackBackgroundPinnedRequests() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.limited", displayName = "Limited Source")
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        var matchCalls = 0
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.limited",
                    matchResultOverride = {
                        matchCalls++
                        MatchResult(
                            matched = false,
                            error = PluginError(
                                code = PluginContract.ErrorCode.ERROR_RATE_LIMITED,
                                message = "Wait",
                                retryAfterMs = 600_000L,
                            ),
                        )
                    },
                ),
            )
        }
        val file = java.io.File.createTempFile("rate-limits", ".txt").apply { delete() }
        var now = 5_000L
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore, clockMs = { now }, cooldownFile = file)
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)
        try {
            // A pinned request reaches the provider and records the wait it asked for.
            dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"), pinnedProviderId = "plugin.limited")
            assertEquals(1, matchCalls)
            assertEquals(600_000L, registry.rateLimitRemainingMs("plugin.limited"))

            // Background work pinned to the same provider is held back without asking it.
            val background = dispatcher.resolvePlayback(
                TrackDescriptor("t2", title = "Two"),
                interactiveTap = false,
                pinnedProviderId = "plugin.limited",
            )
            assertTrue(background is PluginHostResult.Failure)
            assertEquals(1, matchCalls)

            // The wait survives a restart of the host.
            now += 60_000L
            val restarted = ProviderRegistry(catalog, trustStore, clockMs = { now }, cooldownFile = file)
            assertEquals(540_000L, restarted.rateLimitRemainingMs("plugin.limited"))

            // A redirect (another account took over) replaces the long wait with a short one.
            dispatcher.rateLimitRedirect = { _, _ -> 5_000L }
            now += 600_000L
            dispatcher.resolvePlayback(TrackDescriptor("t3", title = "Three"), pinnedProviderId = "plugin.limited")
            assertEquals(2, matchCalls)
            assertEquals(5_000L, registry.rateLimitRemainingMs("plugin.limited"))
        } finally {
            file.delete()
            bindingManager.close()
            fanOut.close()
        }
    }

    /** A dispatcher over [plugins], approved, with [binders] for their services; [use] runs with it. */
    private fun withDispatcher(
        plugins: List<com.music.spotui.plugin.host.discovery.DiscoveredPlugin>,
        binders: Map<String, () -> ExampleTonePluginFixtureBinder>,
        use: suspend (PluginDispatcher, ProviderRegistry) -> Unit,
    ) = runBlocking {
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            plugins.forEach { approvePlugin(it.packageName, it.signingCertSha256, it.capabilities) }
        }
        val connector = FakePluginServiceConnector()
        plugins.forEach { plugin -> connector.register(plugin.componentName) { FakeServiceBindingHandle(binders.getValue(plugin.pluginId)()) } }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore)
        try {
            use(PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions), registry)
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun aPinnedTapAsksAgainWhileTheSourceReceivesTooManyRequests() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.busy", displayName = "Busy Source")
        var matchCalls = 0
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.busy",
                matchResultOverride = {
                    matchCalls++
                    if (matchCalls <= 2) {
                        MatchResult(
                            matched = false,
                            error = PluginError(code = PluginContract.ErrorCode.ERROR_RATE_LIMITED, message = "HTTP 429", retryAfterMs = 40L),
                        )
                    } else {
                        MatchResult(matched = true, providerTrackId = "busy-1")
                    }
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.busy" to binder)) { dispatcher, _ ->
            val result = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"), pinnedProviderId = "plugin.busy")
            assertTrue("played after the source was free again: $result", result is PluginHostResult.Success)
            assertEquals(3, matchCalls)
        }
    }

    @Test
    fun aPinnedTapAsksOnceWhileTheSourceKeepsRefusing() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.busy", displayName = "Busy Source")
        var matchCalls = 0
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.busy",
                matchResultOverride = {
                    matchCalls++
                    MatchResult(
                        matched = false,
                        error = PluginError(code = PluginContract.ErrorCode.ERROR_RATE_LIMITED, message = "HTTP 429"),
                    )
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.busy" to binder)) { dispatcher, registry ->
            registry.recordRateLimitCooldown("plugin.busy", 240_000L)
            val result = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"), pinnedProviderId = "plugin.busy")
            assertTrue("$result", result.errorOrNull() is PluginHostError.PinnedUnavailable)
            assertEquals(1, matchCalls)
        }
    }

    @Test
    fun aPinnedTapDoesNotWaitForItsSourceWhenAnotherCopyCanPlay() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.busy", displayName = "Busy Source")
        var matchCalls = 0
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.busy",
                matchResultOverride = {
                    matchCalls++
                    MatchResult(
                        matched = false,
                        error = PluginError(code = PluginContract.ErrorCode.ERROR_RATE_LIMITED, message = "HTTP 429", retryAfterMs = 10_000L),
                    )
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.busy" to binder)) { dispatcher, _ ->
            val track = TrackDescriptor("t1", title = "One")
            assertFalse(dispatcher.hasNothingNow("plugin.busy", track))
            val result = dispatcher.resolvePlayback(track, pinnedProviderId = "plugin.busy", waitsForPin = false)
            assertTrue("$result", result.errorOrNull() is PluginHostError.PinnedUnavailable)
            assertEquals(1, matchCalls)
            assertTrue("it waits out its rate limit", dispatcher.hasNothingNow("plugin.busy", track))
        }
    }

    @Test
    fun aPinnedTapGivesUpWhenTheSourceAsksForALongWait() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.busy", displayName = "Busy Source")
        var matchCalls = 0
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.busy",
                matchResultOverride = {
                    matchCalls++
                    MatchResult(
                        matched = false,
                        error = PluginError(code = PluginContract.ErrorCode.ERROR_RATE_LIMITED, message = "HTTP 429", retryAfterMs = 60_000L),
                    )
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.busy" to binder)) { dispatcher, _ ->
            val result = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"), pinnedProviderId = "plugin.busy")
            val error = result.errorOrNull() as PluginHostError.PinnedUnavailable
            assertEquals("Busy Source is receiving too many requests right now", error.userMessage)
            assertEquals(1, matchCalls)
        }
    }

    @Test
    fun aTapThatFollowsTheOrderExactlyAsksAWaitingSourceInItsPlace() {
        val first = TestPluginFixtures.discoveredPlugin("plugin.first", displayName = "First")
        val second = TestPluginFixtures.discoveredPlugin("plugin.second", displayName = "Second")
        val asked = mutableListOf<String>()
        fun binder(id: String) = {
            ExampleTonePluginFixtureBinder(
                pluginId = id,
                matchResultOverride = {
                    asked += id
                    MatchResult(matched = true, providerTrackId = "$id-1")
                },
            )
        }
        withDispatcher(
            listOf(first, second),
            mapOf("plugin.first" to binder("plugin.first"), "plugin.second" to binder("plugin.second")),
        ) { dispatcher, registry ->
            val order = registry.getOrderedProviders(com.music.spotui.plugin.host.registry.ProviderCapability.STREAM).map { it.id }
            val firstId = order.first()
            // Background work left the first source in a rate-limit wait.
            registry.recordRateLimitCooldown(firstId, 60_000L)

            val loose = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"))
            assertTrue(loose is PluginHostResult.Success)
            assertFalse("without the switch the waiting source is passed over", firstId in asked)

            asked.clear()
            dispatcher.strictOrder = { true }
            val strict = dispatcher.resolvePlayback(TrackDescriptor("t2", title = "Two"))
            assertEquals(firstId, (strict as PluginHostResult.Success).value.providerId)
            assertEquals(listOf(firstId), asked)
        }
    }

    @Test
    fun aPinnedSourceRuledOutAfterAFailedStreamIsNotReportedAsMissingTheTrack() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.pinned", displayName = "Pinned Source")
        val binder = { ExampleTonePluginFixtureBinder(pluginId = "plugin.pinned") }
        withDispatcher(listOf(plugin), mapOf("plugin.pinned" to binder)) { dispatcher, _ ->
            val result = dispatcher.resolvePlayback(
                TrackDescriptor("t1", title = "One"),
                pinnedProviderId = "plugin.pinned",
                excludedProviderIds = setOf("plugin.pinned"),
            )
            val error = (result as PluginHostResult.Failure).error as PluginHostError.PinnedUnavailable
            assertEquals("Pinned Source could not play this track", error.userMessage)
        }
    }

    @Test
    fun backgroundRequestsToOneExtensionAreSpacedAndTapsAreNot() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.paced", displayName = "Paced")
        val askedAtMs = mutableListOf<Long>()
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.paced",
                matchResultOverride = {
                    askedAtMs += System.nanoTime() / 1_000_000L
                    MatchResult(matched = true, providerTrackId = "paced-1")
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.paced" to binder)) { dispatcher, _ ->
            dispatcher.backgroundSpacingMs = 300L
            val begun = System.nanoTime() / 1_000_000L
            repeat(3) { i ->
                dispatcher.resolvePlayback(TrackDescriptor("b$i", title = "Song $i"), interactiveTap = false, pinnedProviderId = "plugin.paced")
            }
            assertEquals(3, askedAtMs.size)
            // The spacing counts from the turn a request takes. On a busy computer the extension may
            // hear of it late, so the gaps between its answers can be shorter than the spacing.
            val sinceStart = askedAtMs.map { it - begun }
            assertTrue("asked after $sinceStart ms", sinceStart[1] >= 300L && sinceStart[2] >= 600L)

            askedAtMs.clear()
            val started = System.nanoTime() / 1_000_000L
            repeat(3) { i -> dispatcher.resolvePlayback(TrackDescriptor("t$i", title = "Tap $i"), pinnedProviderId = "plugin.paced") }
            // Delayed taps would take at least two spacings; a busy computer alone takes less.
            assertTrue("taps are not delayed", System.nanoTime() / 1_000_000L - started < 580L)
        }
    }

    @Test
    fun theCopyOfTheNextSongIsNotSpacedAndTheRequestAfterItWaitsLonger() {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.paced", displayName = "Paced")
        val askedAtMs = HashMap<String, Long>()
        val binder = {
            ExampleTonePluginFixtureBinder(
                pluginId = "plugin.paced",
                matchResultOverride = { track ->
                    askedAtMs[track.spotishitTrackId] = System.nanoTime() / 1_000_000L
                    MatchResult(matched = true, providerTrackId = "paced-1")
                },
            )
        }
        withDispatcher(listOf(plugin), mapOf("plugin.paced" to binder)) { dispatcher, _ ->
            dispatcher.backgroundSpacingMs = 1_000L
            suspend fun background(id: String, next: Boolean) = dispatcher.resolvePlayback(
                TrackDescriptor(id, title = "Song $id"),
                interactiveTap = false,
                pinnedProviderId = "plugin.paced",
                nextCopy = next,
            )
            background("queue", next = false)
            background("next", next = true)
            assertTrue("the next song is asked for at once", askedAtMs.getValue("next") - askedAtMs.getValue("queue") < 900L)
            background("later", next = false)
            assertTrue("the one after it waits for both", askedAtMs.getValue("later") - askedAtMs.getValue("queue") >= 1_900L)
            assertNull("a copy is not playback", dispatcher.lastPlaybackSourceAtMs("plugin.paced"))
        }
    }

    @Test
    fun repeatedRateLimitsWithoutNamedWaitBackOffLonger() {
        val catalog = PluginCatalog(FakePluginDiscoverySource(emptyList())).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        var now = 10_000L
        val registry = ProviderRegistry(catalog, trustStore, clockMs = { now })

        registry.recordRateLimitCooldown("p", 0L)
        assertEquals(30_000L, registry.rateLimitRemainingMs("p"))

        // A request that was already in flight is refused during the wait: it counts once.
        now += 1_000L
        registry.recordRateLimitCooldown("p", 0L)
        assertEquals(30_000L, registry.rateLimitRemainingMs("p"))

        // Asked again once the wait is over and refused again: the wait doubles, up to 30 minutes.
        now += 30_000L
        registry.recordRateLimitCooldown("p", 0L)
        assertEquals(60_000L, registry.rateLimitRemainingMs("p"))
        repeat(6) {
            now += registry.rateLimitRemainingMs("p")
            registry.recordRateLimitCooldown("p", 0L)
        }
        assertEquals(ProviderRegistry.MAX_ESCALATED_RATE_LIMIT_COOLDOWN_MS, registry.rateLimitRemainingMs("p"))

        // After a quiet period the next refusal starts again from the shortest wait.
        now += ProviderRegistry.RATE_LIMIT_STRIKE_WINDOW_MS + 1L
        registry.recordRateLimitCooldown("p", 0L)
        assertEquals(30_000L, registry.rateLimitRemainingMs("p"))

        // A wait the provider names is kept as given.
        registry.recordRateLimitCooldown("q", 90_000L)
        assertEquals(90_000L, registry.rateLimitRemainingMs("q"))
    }

    @Test
    fun tapRefusedOnOneAccountIsAskedAgainOnAnother() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.accounts", displayName = "Account Source")
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        // The first account is refused; the second account serves the song.
        var account = "a"
        var matchCalls = 0
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.accounts",
                    matchResultOverride = {
                        matchCalls++
                        if (account == "a") {
                            MatchResult(
                                matched = false,
                                error = PluginError(
                                    code = PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
                                    message = "Spotify rejected the session",
                                ),
                            )
                        } else {
                            MatchResult(matched = true, providerTrackId = "song-1")
                        }
                    },
                ),
            )
        }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore)
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)
        try {
            val triedSeen = mutableListOf<Set<String>>()
            dispatcher.accountRefusalRedirect = { _, tried ->
                tried += account
                triedSeen += tried.toSet()
                val next = listOf("a", "b").firstOrNull { it !in tried }
                if (next != null) account = next
                next != null
            }
            val result = dispatcher.resolvePlayback(TrackDescriptor("t1", title = "One"))
            assertTrue(result is PluginHostResult.Success)
            assertEquals(2, matchCalls)
            assertEquals(listOf(setOf("a")), triedSeen)

            // Background work is not moved between accounts.
            account = "a"
            matchCalls = 0
            triedSeen.clear()
            dispatcher.resolvePlayback(
                TrackDescriptor("t2", title = "Two"),
                interactiveTap = false,
                pinnedProviderId = "plugin.accounts",
            )
            assertEquals(1, matchCalls)
            assertTrue(triedSeen.isEmpty())
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun pinnedTrackSuppressesFallbackAndQualityNetworkHeuristics() = runBlocking {
        val pinnedPlugin = TestPluginFixtures.discoveredPlugin("plugin.pinned", displayName = "Monochrome")
        val fallbackPlugin = TestPluginFixtures.discoveredPlugin("plugin.other", displayName = "Other")

        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(pinnedPlugin, fallbackPlugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(pinnedPlugin.packageName, pinnedPlugin.signingCertSha256, pinnedPlugin.capabilities)
            approvePlugin(fallbackPlugin.packageName, fallbackPlugin.signingCertSha256, fallbackPlugin.capabilities)
        }

        var fallbackCalled = false
        val connector = FakePluginServiceConnector()
        connector.register(pinnedPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.pinned",
                    matchResultOverride = { track ->
                        assertTrue(track.pinned)
                        MatchResult(
                            matched = false,
                            error = PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND),
                        )
                    },
                ),
            )
        }
        connector.register(fallbackPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.other",
                    matchResultOverride = {
                        fallbackCalled = true
                        MatchResult(matched = true, providerTrackId = "other-1")
                    },
                ),
            )
        }

        val conditions = FakeDeviceConditionsProvider(
            DeviceConditions(networkType = PluginContract.NetworkType.CELLULAR),
        )
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore)
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)

        try {
            val result = dispatcher.resolvePlayback(
                track = TrackDescriptor("track-pin", title = "Missing Song"),
                pinnedProviderId = "plugin.pinned",
            )
            assertFalse(fallbackCalled)
            assertTrue(result is PluginHostResult.Failure)
            val error = result.errorOrNull() as PluginHostError.PinnedUnavailable
            assertEquals("Monochrome doesn't have this track", error.userMessage)
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun accountSuspendedAutoDisablesAndQualityUnavailableFallsBackToLossless() = runBlocking {
        val suspendedPlugin = TestPluginFixtures.discoveredPlugin("plugin.susp", displayName = "Suspended")
        val atmosPlugin = TestPluginFixtures.discoveredPlugin("plugin.atmos", displayName = "AtmosSource")

        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(suspendedPlugin, atmosPlugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(suspendedPlugin.packageName, suspendedPlugin.signingCertSha256, suspendedPlugin.capabilities)
            approvePlugin(atmosPlugin.packageName, atmosPlugin.signingCertSha256, atmosPlugin.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, listOf("plugin.susp", "plugin.atmos"))
        }

        val seenQualities = mutableListOf<String>()
        val connector = FakePluginServiceConnector()
        connector.register(suspendedPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.susp",
                    matchResultOverride = {
                        MatchResult(
                            matched = false,
                            error = PluginError(
                                code = PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED,
                                message = "Account suspended",
                            ),
                        )
                    },
                ),
            )
        }
        connector.register(atmosPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.atmos",
                    streamResultOverride = { track, _ ->
                        seenQualities += track.preferredQuality
                        if (track.preferredQuality == PluginContract.Quality.ATMOS) {
                            StreamResult(
                                status = PluginContract.StreamStatus.ERROR,
                                fallbackToLossless = true,
                                error = PluginError(code = PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE),
                            )
                        } else {
                            StreamResult(
                                status = PluginContract.StreamStatus.OK,
                                transportType = PluginContract.TransportType.URL,
                                streamUrl = "https://example.invalid/lossless.flac",
                            )
                        }
                    },
                ),
            )
        }

        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            timeoutConfig = HostTimeoutConfig(),
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore, ordering)
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)

        val collectedEvents = mutableListOf<DispatcherEvent>()
        val collectorJob = launch {
            dispatcher.events.take(1).toList(collectedEvents)
        }

        try {
            val res = dispatcher.resolvePlayback(
                TrackDescriptor("t-atmos", preferredQuality = PluginContract.Quality.ATMOS),
            )
            assertTrue(res is PluginHostResult.Success)
            val resolved = (res as PluginHostResult.Success).value
            assertEquals("plugin.atmos", resolved.providerId)
            assertEquals(listOf(PluginContract.Quality.ATMOS, PluginContract.Quality.LOSSLESS), seenQualities)
            assertFalse(trustStore.isPluginEnabled(suspendedPlugin))
            collectorJob.join()
            assertTrue(collectedEvents.firstOrNull() is DispatcherEvent.AccountSuspended)
        } finally {
            collectorJob.cancel()
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun startDownloadWritesStagingFileAndEnforcesWatchdog() = runBlocking {
        val dlPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "plugin.dl",
            displayName = "Downloader",
            capabilities = PluginContract.Capability.CAP_DOWNLOAD,
        )
        val stalledPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "plugin.stalled",
            displayName = "StalledDownloader",
            capabilities = PluginContract.Capability.CAP_DOWNLOAD,
        )

        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(dlPlugin, stalledPlugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(dlPlugin.packageName, dlPlugin.signingCertSha256, dlPlugin.capabilities)
            approvePlugin(stalledPlugin.packageName, stalledPlugin.signingCertSha256, stalledPlugin.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.DOWNLOAD, listOf("plugin.stalled", "plugin.dl"))
        }

        var cancelledId: String? = null
        val stalledProvider = object : com.music.spotui.plugin.api.v1.IDownloadProvider.Stub() {
            override fun canDownload(track: TrackDescriptor): Boolean = true
            override fun startDownload(
                request: com.music.spotui.plugin.api.v1.DownloadRequest,
                callback: com.music.spotui.plugin.api.v1.IDownloadCallback,
            ) {
                // Intentionally never reports progress or completion to trigger watchdog.
            }

            override fun cancelDownload(requestId: String) {
                cancelledId = requestId
            }
        }

        val workingProvider = object : com.music.spotui.plugin.api.v1.IDownloadProvider.Stub() {
            override fun canDownload(track: TrackDescriptor): Boolean = true
            override fun startDownload(
                request: com.music.spotui.plugin.api.v1.DownloadRequest,
                callback: com.music.spotui.plugin.api.v1.IDownloadCallback,
            ) {
                val payload = "downloaded-audio-bytes".toByteArray()
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(request.targetFd).use { out ->
                    out.write(payload)
                    out.flush()
                }
                callback.onProgress(request.requestId, payload.size.toLong(), payload.size.toLong())
                callback.onCompleted(
                    request.requestId,
                    com.music.spotui.plugin.api.v1.AudioMetadata(mimeType = "audio/flac", lossless = true),
                )
            }

            override fun cancelDownload(requestId: String) {}
        }

        val connector = FakePluginServiceConnector()
        connector.register(stalledPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.stalled",
                    downloadProviderOverride = stalledProvider,
                ),
            )
        }
        connector.register(dlPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.dl",
                    downloadProviderOverride = workingProvider,
                ),
            )
        }

        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val timeoutConfig = HostTimeoutConfig(downloadWatchdogTimeoutMs = 120L)
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            timeoutConfig = timeoutConfig,
            mainThreadGuard = MainThreadGuard { false },
        )
        val dispatcher = PluginDispatcher(
            registry = ProviderRegistry(catalog, trustStore, ordering),
            bindingManager = bindingManager,
            trustStore = trustStore,
            catalog = catalog,
            deviceConditionsProvider = conditions,
            timeoutConfig = timeoutConfig,
        )

        val stagingDir = kotlin.io.path.createTempDirectory("spotishit-dl-test").toFile()
        try {
            val progressSeen = mutableListOf<Long>()
            val outcome = dispatcher.startDownload(
                track = TrackDescriptor("track-dl", title = "Download Me"),
                stagingDir = stagingDir,
                onProgress = { progressSeen += it.bytesWritten },
            )
            assertTrue(outcome is PluginHostResult.Success)
            val dl = (outcome as PluginHostResult.Success).value
            assertEquals("plugin.dl", dl.providerId)
            assertEquals("downloaded-audio-bytes", dl.stagingFile!!.readText())
            assertTrue(cancelledId != null)
            assertEquals(listOf(22L), progressSeen)
        } finally {
            stagingDir.deleteRecursively()
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun startDownloadFollowsPlaybackIdentityRules() = runBlocking {
        val ids = listOf("plugin.a", "plugin.b", "plugin.c")
        val plugins = ids.map {
            TestPluginFixtures.discoveredPlugin(pluginId = it, displayName = it, capabilities = PluginContract.Capability.CAP_DOWNLOAD)
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            plugins.forEach { approvePlugin(it.packageName, it.signingCertSha256, it.capabilities) }
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.DOWNLOAD, ids)
        }
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val connector = FakePluginServiceConnector()
        for (plugin in plugins) {
            val provider = object : com.music.spotui.plugin.api.v1.IDownloadProvider.Stub() {
                override fun canDownload(track: TrackDescriptor): Boolean = true
                override fun startDownload(
                    request: com.music.spotui.plugin.api.v1.DownloadRequest,
                    callback: com.music.spotui.plugin.api.v1.IDownloadCallback,
                ) {
                    asked += plugin.pluginId
                    val payload = "audio-${plugin.pluginId}".toByteArray()
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(request.targetFd).use { it.write(payload) }
                    callback.onProgress(request.requestId, payload.size.toLong(), payload.size.toLong())
                    callback.onCompleted(request.requestId, com.music.spotui.plugin.api.v1.AudioMetadata())
                }

                override fun cancelDownload(requestId: String) {}
            }
            connector.register(plugin.componentName) {
                FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId, downloadProviderOverride = provider))
            }
        }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            timeoutConfig = HostTimeoutConfig(),
            mainThreadGuard = MainThreadGuard { false },
        )
        val dispatcher = PluginDispatcher(
            registry = ProviderRegistry(catalog, trustStore, ordering),
            bindingManager = bindingManager,
            trustStore = trustStore,
            catalog = catalog,
            deviceConditionsProvider = conditions,
            timeoutConfig = HostTimeoutConfig(),
        )
        val stagingDir = kotlin.io.path.createTempDirectory("spotishit-dl-identity").toFile()
        try {
            val track = TrackDescriptor("track-identity", title = "Same Song")

            // A provider the caller leaves out is never asked.
            val first = dispatcher.startDownload(track, stagingDir, excludedProviderIds = setOf("plugin.a"))
            assertEquals("plugin.b", (first as PluginHostResult.Success).value.providerId)
            assertEquals(listOf("plugin.b"), asked.toList())

            // A provider that served different audio for the track is skipped, as in playback.
            asked.clear()
            dispatcher.reportWrongTrack("plugin.b", track)
            val second = dispatcher.startDownload(track, stagingDir, excludedProviderIds = setOf("plugin.a"))
            assertEquals("plugin.c", (second as PluginHostResult.Success).value.providerId)
            assertEquals(listOf("plugin.c"), asked.toList())

            // A file the check rejects is discarded and the next provider is asked.
            asked.clear()
            var rejectedFile: java.io.File? = null
            val third = dispatcher.startDownload(
                TrackDescriptor("track-other", title = "Other Song"),
                stagingDir,
                verify = { outcome ->
                    if (outcome.providerId == "plugin.a") {
                        rejectedFile = outcome.stagingFile
                        PluginHostError.BindingFailed("plugin.a", "different recording")
                    } else {
                        null
                    }
                },
            )
            val served = (third as PluginHostResult.Success).value
            assertEquals("plugin.b", served.providerId)
            assertEquals("audio-plugin.b", served.stagingFile!!.readText())
            assertEquals(listOf("plugin.a", "plugin.b"), asked.toList())
            assertTrue(rejectedFile != null && !rejectedFile!!.exists())
        } finally {
            stagingDir.deleteRecursively()
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun fetchLyricsReadsContentFromPipeDescriptorWhenInlineContentNull() = runBlocking {
        val lyricsPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "plugin.lyrics",
            displayName = "PipeLyrics",
            capabilities = PluginContract.Capability.CAP_LYRICS,
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(lyricsPlugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(lyricsPlugin.packageName, lyricsPlugin.signingCertSha256, lyricsPlugin.capabilities)
        }

        val lyricsBinder = object : com.music.spotui.plugin.api.v1.ILyricsProvider.Stub() {
            override fun fetchLyrics(
                query: com.music.spotui.plugin.api.v1.LyricsQuery,
            ): com.music.spotui.plugin.api.v1.LyricsResult {
                val pipe = android.os.ParcelFileDescriptor.createReliablePipe()
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    out.write("[00:01.00] Hello world".toByteArray(Charsets.UTF_8))
                }
                return com.music.spotui.plugin.api.v1.LyricsResult(
                    found = true,
                    syncType = PluginContract.LyricsSyncType.LINE,
                    content = null,
                    contentFd = pipe[0],
                    format = "lrc",
                )
            }
        }

        val connector = FakePluginServiceConnector()
        connector.register(lyricsPlugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(
                    pluginId = "plugin.lyrics",
                    lyricsProviderOverride = lyricsBinder,
                ),
            )
        }

        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val dispatcher = PluginDispatcher(
            registry = ProviderRegistry(catalog, trustStore),
            bindingManager = bindingManager,
            trustStore = trustStore,
            catalog = catalog,
            deviceConditionsProvider = conditions,
        )

        try {
            val res = dispatcher.fetchLyrics(
                com.music.spotui.plugin.api.v1.LyricsQuery(
                    track = TrackDescriptor("t-lyr", title = "Lyrics Song"),
                ),
            )
            assertTrue(res is PluginHostResult.Success)
            val resolved = (res as PluginHostResult.Success).value
            assertEquals("plugin.lyrics", resolved.providerId)
            assertEquals("[00:01.00] Hello world", resolved.resolvedContent)
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }

    @Test
    fun disabledOrUnapprovedDangerousBuiltInPluginLeavesRegistryAndReturnsToPreviousPosition() {
        val dangerous = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.firefox",
            displayName = "Firefox Web Player",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
        ).copy(dangerousModeRequested = true, dangerousEntryClass = "com.music.spotui.plugin.firefox.Entry")
        val direct = object : BuiltInProvider {
            override val providerId: String = "direct"
            override val displayName: String = "Direct"
            override val capabilities: Set<ProviderCapability> =
                setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(dangerous))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(dangerous.packageName, dangerous.signingCertSha256, dangerous.capabilities)
            grantDangerousMode(dangerous.packageName, dangerous.signingCertSha256)
        }
        val orderingStore = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, listOf(dangerous.pluginId, direct.providerId))
            setProviderOrder(ProviderCapability.DOWNLOAD, listOf(dangerous.pluginId, direct.providerId))
        }
        val registry = ProviderRegistry(
            catalog = catalog,
            trustStore = trustStore,
            orderingStore = orderingStore,
            builtInProviders = listOf(direct),
            dangerousModeLoadedProvider = { true },
        )
        registry.registerBuiltInProvider(object : BuiltInProvider {
            override val providerId: String = dangerous.pluginId
            override val displayName: String = "Firefox Web Player"
            override val capabilities: Set<ProviderCapability> =
                setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        })

        assertEquals(
            listOf(dangerous.pluginId, direct.providerId),
            registry.getOrderedProviders(ProviderCapability.STREAM).map { it.id },
        )
        assertTrue(registry.findCandidate(dangerous.pluginId) is ProviderCandidate.BuiltIn)

        trustStore.setEnabled(dangerous.packageName, false)
        assertEquals(listOf(direct.providerId), registry.getOrderedProviders(ProviderCapability.STREAM).map { it.id })
        assertEquals(listOf(direct.providerId), registry.getOrderedProviders(ProviderCapability.DOWNLOAD).map { it.id })
        assertEquals(null, registry.findCandidate(dangerous.pluginId))

        trustStore.setEnabled(dangerous.packageName, true)
        assertEquals(
            listOf(dangerous.pluginId, direct.providerId),
            registry.getOrderedProviders(ProviderCapability.STREAM).map { it.id },
        )

        trustStore.revokeDangerousMode(dangerous.packageName)
        assertEquals(listOf(direct.providerId), registry.getOrderedProviders(ProviderCapability.STREAM).map { it.id })
        assertEquals(null, registry.findCandidate(dangerous.pluginId))
    }

    @Test
    fun builtInClaimRunsAtMostOnceAcrossPremiumTierPassesAndPrefetchGateBlocksSuppressedPlugins() = runBlocking {
        var claimCalls = 0
        val builtIn = object : BuiltInProvider {
            override val providerId: String = "direct"
            override val displayName: String = "Direct"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)

            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim>? {
                claimCalls++
                return PluginHostResult.Failure(
                    PluginHostError.PluginReported(
                        providerId,
                        PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Direct unavailable"),
                    ),
                )
            }
        }
        val ext = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.noteburner",
            displayName = "NoteBurner",
            capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
                PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_PREFETCH,
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(ext))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(ext.packageName, ext.signingCertSha256, ext.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, listOf("direct", ext.pluginId))
        }
        var prefetchDispatched = 0
        val connector = FakePluginServiceConnector()
        connector.register(ext.componentName) {
            FakeServiceBindingHandle(
                object : com.music.spotui.plugin.api.v1.ISpotishitPlugin.Stub() {
                    override fun getPluginInfo(hostApiVersion: Int): com.music.spotui.plugin.api.v1.PluginInfo =
                        com.music.spotui.plugin.api.v1.PluginInfo(
                            pluginId = ext.pluginId,
                            displayName = "NoteBurner",
                            versionName = "1.0.0",
                            versionCode = 1L,
                            author = "Spotishit Contributors",
                            description = "Test fixture",
                            apiVersion = PluginContract.API_VERSION,
                            minHostApiVersion = PluginContract.MIN_SUPPORTED_HOST_API_VERSION,
                            capabilities = ext.capabilities,
                            defaultPriority = 10,
                        )
                    override fun getStatus(): com.music.spotui.plugin.api.v1.PluginStatus =
                        com.music.spotui.plugin.api.v1.PluginStatus(ready = true, authenticated = true)
                    override fun initialize(hostConfig: android.os.Bundle?, hostCallback: com.music.spotui.plugin.api.v1.IHostCallback?) {}
                    override fun shutdown() {}
                    override fun getMediaSource(): com.music.spotui.plugin.api.v1.IMediaSourcePlugin =
                        object : com.music.spotui.plugin.api.v1.IMediaSourcePlugin.Stub() {
                            override fun matchTrack(track: TrackDescriptor): MatchResult = MatchResult(matched = false)
                            override fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): StreamResult =
                                StreamResult(status = PluginContract.StreamStatus.NOT_FOUND)
                            override fun prefetchHints(hint: com.music.spotui.plugin.api.v1.PrefetchHint?) { prefetchDispatched++ }
                            override fun cancelPrefetch(epoch: Long) {}
                            override fun notifyNowPlayingSelected(trackId: String?, selected: Boolean) {}
                            override fun prefetchWithConditions(
                                hint: com.music.spotui.plugin.api.v1.PrefetchHint?,
                                conditions: android.os.Bundle?,
                            ) {
                                prefetchDispatched++
                            }
                        }
                    override fun getDownloadProvider(): com.music.spotui.plugin.api.v1.IDownloadProvider? = null
                    override fun getLyricsProvider(): com.music.spotui.plugin.api.v1.ILyricsProvider? = null
                    override fun getConnectPlugin(): com.music.spotui.plugin.api.v1.IConnectPlugin? = null
                    override fun getSettingsProvider(): com.music.spotui.plugin.api.v1.IPluginSettingsProvider? = null
                    override fun getRadioProvider(): com.music.spotui.plugin.api.v1.IRadioProvider? = null
                    override fun getLibraryProvider(): com.music.spotui.plugin.api.v1.IMusicLibraryProvider? = null
                    override fun onDeviceConditionsChanged(deviceConditions: android.os.Bundle?) {}
                    override fun onHostAuthChanged(serviceId: String?, authState: android.os.Bundle?) {}
                },
            )
        }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore, ordering, listOf(builtIn))
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions)

        try {
            val res = dispatcher.resolvePlayback(
                TrackDescriptor("t-multi", title = "MultiPass", preferredQuality = PluginContract.Quality.ATMOS),
            )
            assertTrue(res is PluginHostResult.Failure)
            assertEquals("BuiltIn claimPlayback must run once even across ATMOS -> LOSSLESS passes", 1, claimCalls)

            dispatcher.prefetchAllowedForPlugin = { plugin, _ -> plugin.pluginId != ext.pluginId }
            dispatcher.dispatchPrefetch(listOf(TrackDescriptor("t-p", title = "Prefetch")), urgent = true)
            assertEquals(0, prefetchDispatched)
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }
}
