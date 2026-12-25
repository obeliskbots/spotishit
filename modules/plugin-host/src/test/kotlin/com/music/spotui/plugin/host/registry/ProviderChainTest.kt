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
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.dispatch.PlaybackPass
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.dispatch.SourceMemory
import com.music.spotui.plugin.host.dispatch.SourceTimings
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Covers the seeded provider order per capability and quality tier, user overrides, exclusion,
 * the Lossless pass for premium tiers, and built-in claims for playback and download.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderChainTest {

    private val mono = TestPluginFixtures.discoveredPlugin(
        ProviderDefaults.MONOCHROME_ID,
        displayName = "Monochrome",
        capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_DOWNLOAD,
    )
    private val youtube = TestPluginFixtures.discoveredPlugin(
        ProviderDefaults.YOUTUBE_ID,
        displayName = "YouTube",
        capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_DOWNLOAD,
    )
    private val other = TestPluginFixtures.discoveredPlugin(
        "plugin.other",
        displayName = "Other",
        capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_DOWNLOAD,
    )

    private fun directProvider(
        streamClaim: PluginHostResult<PlaybackClaim>? = null,
        downloadClaim: PluginHostResult<Boolean>? = null,
        onClaim: () -> Unit = {},
    ): BuiltInProvider = object : BuiltInProvider {
        override val providerId: String = ProviderDefaults.DIRECT_ID
        override val displayName: String = "Direct (built in)"
        override val capabilities: Set<ProviderCapability> =
            setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)

        override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim>? {
            onClaim()
            return streamClaim
        }

        override suspend fun downloadClaimed(track: TrackDescriptor): PluginHostResult<Boolean>? =
            downloadClaim
    }

    private fun registry(
        ordering: ProviderOrderingStore,
        plugins: List<DiscoveredPlugin>,
        builtIns: List<BuiltInProvider>,
    ): ProviderRegistry {
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            plugins.forEach { approvePlugin(it.packageName, it.signingCertSha256, it.capabilities) }
        }
        return ProviderRegistry(catalog, trust, ordering, builtIns)
    }

    private fun ids(list: List<ProviderCandidate>): List<String> = list.map { it.id }

    @Test
    fun seedsKeepDirectFirstAtStandardTiersAndPromoteMonochromeAtLossless() {
        val registry = registry(
            ProviderOrderingStore(InMemoryProviderOrderingStorage()),
            listOf(mono, youtube, other),
            listOf(directProvider()),
        )
        val direct = ProviderDefaults.DIRECT_ID
        val yt = ProviderDefaults.YOUTUBE_ID
        val mo = ProviderDefaults.MONOCHROME_ID

        // Standard tiers: Direct, then YouTube; other installed providers follow by priority and ID.
        assertEquals(
            listOf(direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.HIGH)),
        )
        assertEquals(
            listOf(direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.DATA_SAVER)),
        )
        // Lossless and Hi-Res: Monochrome first, then Direct.
        assertEquals(
            listOf(mo, direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.LOSSLESS)),
        )
        assertEquals(
            listOf(mo, direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.HIRES)),
        )
        assertEquals(
            listOf(mo, direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.ATMOS)),
        )
    }

    @Test
    fun dataSaverAsksTheSourcesOfHighForTheirSmallVersionFirst() {
        val high = PluginContract.Quality.HIGH
        val saver = PluginContract.Quality.DATA_SAVER
        val large = other.copy(pluginId = "plugin.large", packageName = "plugin.large", supportedQualities = listOf(high))
        val small = other.copy(pluginId = "plugin.small", packageName = "plugin.small", supportedQualities = listOf(saver, high))
        val lossless = other.copy(
            pluginId = "plugin.lossless", packageName = "plugin.lossless",
            supportedQualities = listOf(PluginContract.Quality.LOSSLESS),
        )
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        val registry = registry(ordering, listOf(large, small, lossless), listOf(directProvider()))
        val direct = ProviderDefaults.DIRECT_ID
        ordering.setProviderOrder(ProviderCapability.STREAM, listOf("plugin.large", "plugin.small", direct), high)

        assertEquals(
            listOf("plugin.large", "plugin.small", direct),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, high)),
        )
        assertEquals(
            listOf("plugin.small", direct, "plugin.large"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, saver)),
        )
    }

    @Test
    fun losslessAsksTheSourcesThatOnlyHaveHighAfterAllOthers() {
        val high = PluginContract.Quality.HIGH
        val lossless = PluginContract.Quality.LOSSLESS
        val compressed = other.copy(pluginId = "plugin.high", packageName = "plugin.high", supportedQualities = listOf(high))
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        val registry = registry(ordering, listOf(compressed, mono, youtube), listOf(directProvider()))
        val direct = ProviderDefaults.DIRECT_ID
        val yt = ProviderDefaults.YOUTUBE_ID
        val mo = ProviderDefaults.MONOCHROME_ID

        for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
            assertEquals(listOf(mo, direct, yt, "plugin.high"), ids(registry.getOrderedProviders(capability, lossless)))
            // It is no part of the Lossless order that the listener arranges.
            assertEquals(listOf(mo, direct, yt), registry.lineup(capability, lossless).active)
            assertEquals(emptyList<String>(), registry.lineup(capability, lossless).spare)
        }
        // The tiers above Lossless step down to Lossless, not to High.
        assertEquals(
            listOf(mo, direct, yt),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.HIRES)),
        )
        // A source that the listener took out of the High order is not asked at Lossless either.
        ordering.setLineup(ProviderCapability.STREAM, listOf(direct, yt), setOf("plugin.high"), high)
        assertEquals(listOf(mo, direct, yt), ids(registry.getOrderedProviders(ProviderCapability.STREAM, lossless)))
    }

    @Test
    fun aLosslessSourceThatIsTheOnlyOnePlaysAtHigh() {
        val high = PluginContract.Quality.HIGH
        val lossless = PluginContract.Quality.LOSSLESS
        val direct = ProviderDefaults.DIRECT_ID
        val flac = other.copy(pluginId = "plugin.flac", packageName = "plugin.flac", supportedQualities = listOf(lossless))
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        fun atHigh(vararg plugins: DiscoveredPlugin, without: Set<String> = emptySet()) =
            registry(ordering, plugins.toList(), listOf(directProvider())).let { registry ->
                listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
                    .map { ids(registry.getOrderedProviders(it, high, excludedProviderIds = without)) }
                    .distinct().single()
            }

        assertEquals(listOf(direct, "plugin.flac"), atHigh(flac))
        // One that is not to be asked again stays out, and Direct does not count as another source.
        assertEquals(listOf(direct), atHigh(flac, without = setOf("plugin.flac")))
        assertEquals(listOf("plugin.flac"), atHigh(flac, without = setOf(direct)))
        // With a source for High the large files are left alone.
        assertEquals(listOf(direct, ProviderDefaults.YOUTUBE_ID), atHigh(flac, youtube))
        // A source that the listener took out of the Lossless order is not asked at High either.
        ordering.setLineup(ProviderCapability.STREAM, listOf(direct), setOf("plugin.flac"), lossless)
        ordering.setLineup(ProviderCapability.DOWNLOAD, listOf(direct), setOf("plugin.flac"), lossless)
        assertEquals(listOf(direct), atHigh(flac))
    }

    @Test
    fun downloadSeedIsIndependentOfPlaybackSeed() {
        val registry = registry(
            ProviderOrderingStore(InMemoryProviderOrderingStorage()),
            listOf(mono, youtube, other),
            listOf(directProvider()),
        )
        val direct = ProviderDefaults.DIRECT_ID
        val yt = ProviderDefaults.YOUTUBE_ID
        val mo = ProviderDefaults.MONOCHROME_ID

        // Downloads at standard tiers put Direct and Monochrome ahead of generic YouTube.
        assertEquals(
            listOf(direct, mo, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.DOWNLOAD, PluginContract.Quality.HIGH)),
        )
        assertEquals(
            listOf(mo, direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.DOWNLOAD, PluginContract.Quality.LOSSLESS)),
        )
    }

    @Test
    fun seedsOnlyNameInstalledProvidersAndDoNotChangeWithoutPlugins() {
        val registry = registry(
            ProviderOrderingStore(InMemoryProviderOrderingStorage()),
            emptyList(),
            listOf(directProvider()),
        )
        // With no plugins installed, Direct is the only candidate at every tier.
        for (tier in listOf(
            PluginContract.Quality.DATA_SAVER,
            PluginContract.Quality.HIGH,
            PluginContract.Quality.LOSSLESS,
            PluginContract.Quality.HIRES,
            PluginContract.Quality.ATMOS,
        )) {
            assertEquals(listOf(ProviderDefaults.DIRECT_ID), ids(registry.getOrderedProviders(ProviderCapability.STREAM, tier)))
            assertEquals(listOf(ProviderDefaults.DIRECT_ID), ids(registry.getOrderedProviders(ProviderCapability.DOWNLOAD, tier)))
        }
        assertEquals(listOf(ProviderDefaults.DIRECT_ID), ids(registry.getOrderedProviders(ProviderCapability.STREAM)))
    }

    @Test
    fun userOrderOverridesSeedForItsCapabilityAndTierOnly() {
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage())
        val registry = registry(ordering, listOf(mono, youtube, other), listOf(directProvider()))
        val direct = ProviderDefaults.DIRECT_ID
        val yt = ProviderDefaults.YOUTUBE_ID
        val mo = ProviderDefaults.MONOCHROME_ID

        ordering.setProviderOrder(
            ProviderCapability.DOWNLOAD,
            listOf("plugin.other", direct),
            qualityTier = PluginContract.Quality.LOSSLESS,
        )

        // The saved download order applies only to downloads at Lossless. At a lossless tier the
        // sources that return lossless audio (Monochrome here) are still asked first.
        assertEquals(
            listOf(mo, "plugin.other", direct, yt),
            ids(registry.getOrderedProviders(ProviderCapability.DOWNLOAD, PluginContract.Quality.LOSSLESS)),
        )
        assertEquals(
            listOf(mo, direct, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.STREAM, PluginContract.Quality.LOSSLESS)),
        )
        assertEquals(
            listOf(direct, mo, yt, "plugin.other"),
            ids(registry.getOrderedProviders(ProviderCapability.DOWNLOAD, PluginContract.Quality.HIGH)),
        )
    }

    @Test
    fun excludedProvidersAreRemovedFromTheChain() {
        val registry = registry(
            ProviderOrderingStore(InMemoryProviderOrderingStorage()),
            listOf(mono, youtube),
            listOf(directProvider()),
        )
        assertEquals(
            listOf(ProviderDefaults.YOUTUBE_ID),
            ids(
                registry.getOrderedProviders(
                    ProviderCapability.STREAM,
                    PluginContract.Quality.HIGH,
                    excludedProviderIds = setOf(ProviderDefaults.DIRECT_ID),
                ),
            ),
        )
    }

    @Test
    fun premiumMissRetriesEachCandidateOnceAtLossless() = runBlocking {
        val seen = mutableListOf<String>()
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = ProviderDefaults.MONOCHROME_ID,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { track, _ ->
                seen += track.preferredQuality
                if (track.preferredQuality == PluginContract.Quality.LOSSLESS) {
                    StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.URL,
                        streamUrl = "https://example.invalid/lossless",
                    )
                } else {
                    StreamResult(status = PluginContract.StreamStatus.NOT_FOUND)
                }
            },
        )
        val harness = Harness(
            plugins = listOf(mono),
            fixtures = mapOf(mono.componentName to fixture),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(ProviderDefaults.MONOCHROME_ID))
            },
        )
        try {
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.ATMOS),
            ).getOrNull()
            assertEquals("https://example.invalid/lossless", resolved?.streamResult?.streamUrl)
            assertEquals(listOf(PluginContract.Quality.ATMOS, PluginContract.Quality.LOSSLESS), seen)
        } finally {
            harness.close()
        }
    }

    @Test
    fun builtInClaimReturnsWithoutStreamAndExclusionContinuesTheChain() = runBlocking {
        val claimed = mutableListOf<String>()
                val direct = directProvider(streamClaim = PluginHostResult.Success(PlaybackClaim(ProviderDefaults.DIRECT_ID)))
        val tracking = object : BuiltInProvider by direct {
            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim>? {
                claimed += track.spotishitTrackId
                return direct.claimPlayback(track)
            }
        }
        val ok = TestPluginFixtures.discoveredPlugin("plugin.ok", displayName = "Working")
        val harness = Harness(
            plugins = listOf(ok),
            fixtures = mapOf(ok.componentName to okStreamFixture("plugin.ok")),
            builtIns = listOf(tracking),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(ProviderDefaults.DIRECT_ID, "plugin.ok"))
            },
        )
        try {
            val first = harness.dispatcher.resolvePlayback(TrackDescriptor("t1")).getOrNull()
            assertEquals(ProviderDefaults.DIRECT_ID, first?.providerId)
            assertTrue(first?.claimed == true)
            assertNull(first?.streamResult)
            assertEquals(listOf("t1"), claimed)

            val second = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1"),
                excludedProviderIds = setOf(ProviderDefaults.DIRECT_ID),
            ).getOrNull()
            assertEquals("plugin.ok", second?.providerId)
            assertEquals("https://example.invalid/ok", second?.streamResult?.streamUrl)
            assertFalse(second?.claimed == true)
        } finally {
            harness.close()
        }
    }

    @Test
    fun failedBuiltInClaimMovesOnToTheNextCandidate() = runBlocking {
        val failure = PluginHostResult.Failure(
            PluginHostError.PluginReported(
                ProviderDefaults.DIRECT_ID,
                PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "No direct copy"),
            ),
        )
        val ok = TestPluginFixtures.discoveredPlugin("plugin.ok", displayName = "Working")
        val harness = Harness(
            plugins = listOf(ok),
            fixtures = mapOf(ok.componentName to okStreamFixture("plugin.ok")),
            builtIns = listOf(directProvider(streamClaim = failure)),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(ProviderDefaults.DIRECT_ID, "plugin.ok"))
            },
        )
        try {
            val resolved = harness.dispatcher.resolvePlayback(TrackDescriptor("t1")).getOrNull()
            assertEquals("plugin.ok", resolved?.providerId)
            assertEquals(listOf(ProviderDefaults.DIRECT_ID), resolved?.attempts?.map { it.providerId })
        } finally {
            harness.close()
        }
    }

    @Test
    fun preferredExtensionFinishesBeforeDirectIsTried() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.slow", displayName = "Slow")
        var directTried = false
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            streamResultOverride = { _, _ ->
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/slow",
                )
            },
        )
        val harness = Harness(
            plugins = listOf(plugin),
            fixtures = mapOf(plugin.componentName to fixture),
            builtIns = listOf(directProvider(onClaim = { directTried = true })),
            ordering = ProviderOrderingStore().apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(plugin.pluginId, ProviderDefaults.DIRECT_ID))
            },
            timeoutConfig = HostTimeoutConfig(extensionLookupBudgetMs = 2_000L),
        )
        try {
            val result = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.HIGH),
            ).getOrNull()
            assertEquals(plugin.pluginId, result?.providerId)
            assertFalse(directTried)
        } finally {
            harness.close()
        }
    }

    @Test
    fun slowExtensionPastTheLookupBudgetYieldsToDirect() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.slow", displayName = "Slow")
        val streamStarted = CompletableDeferred<Unit>()
        val finishStream = CountDownLatch(1)
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            streamResultOverride = { _, _ ->
                streamStarted.complete(Unit)
                check(finishStream.await(5, TimeUnit.SECONDS))
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/slow",
                )
            },
        )
        val harness = Harness(
            plugins = listOf(plugin),
            fixtures = mapOf(plugin.componentName to fixture),
            builtIns = listOf(directProvider(streamClaim = PluginHostResult.Success(PlaybackClaim(ProviderDefaults.DIRECT_ID)))),
            ordering = ProviderOrderingStore().apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(plugin.pluginId, ProviderDefaults.DIRECT_ID))
            },
            timeoutConfig = HostTimeoutConfig(extensionLookupBudgetMs = 100L),
        )
        try {
            val result = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.HIGH),
            ).getOrNull()
            assertEquals(ProviderDefaults.DIRECT_ID, result?.providerId)
            assertTrue(result?.claimed == true)
            // The extension did not fail, so it is not reported as a failed attempt.
            assertTrue(result?.attempts.orEmpty().isEmpty())
            withTimeout(2_000L) { streamStarted.await() }
        } finally {
            finishStream.countDown()
            harness.close()
        }
    }

    @Test
    fun slowExtensionIsAwaitedWhenDirectDeclinesAfterTheBudget() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.slow", displayName = "Slow")
        val directTried = CountDownLatch(1)
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            streamResultOverride = { _, _ ->
                check(directTried.await(5, TimeUnit.SECONDS))
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/slow",
                )
            },
        )
        val declined = PluginHostResult.Failure(
            PluginHostError.PluginReported(
                ProviderDefaults.DIRECT_ID,
                PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "No direct copy"),
            ),
        )
        val harness = Harness(
            plugins = listOf(plugin),
            fixtures = mapOf(plugin.componentName to fixture),
            builtIns = listOf(directProvider(streamClaim = declined, onClaim = { directTried.countDown() })),
            ordering = ProviderOrderingStore().apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(plugin.pluginId, ProviderDefaults.DIRECT_ID))
            },
            timeoutConfig = HostTimeoutConfig(extensionLookupBudgetMs = 100L),
        )
        try {
            val result = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.HIGH),
            ).getOrNull()
            assertEquals(plugin.pluginId, result?.providerId)
            assertEquals("https://example.invalid/slow", result?.streamResult?.streamUrl)
            assertEquals(listOf(ProviderDefaults.DIRECT_ID), result?.attempts?.map { it.providerId })
        } finally {
            directTried.countDown()
            harness.close()
        }
    }

    @Test
    fun pinnedBuiltInClaimFailureDoesNotFallBack() = runBlocking {
        val failure = PluginHostResult.Failure(
            PluginHostError.PluginReported(
                ProviderDefaults.DIRECT_ID,
                PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "No direct copy"),
            ),
        )
        val ok = TestPluginFixtures.discoveredPlugin("plugin.ok", displayName = "Working")
        val harness = Harness(
            plugins = listOf(ok),
            fixtures = mapOf(ok.componentName to okStreamFixture("plugin.ok")),
            builtIns = listOf(directProvider(streamClaim = failure)),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()),
        )
        try {
            val result = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", pinned = true),
                pinnedProviderId = ProviderDefaults.DIRECT_ID,
            )
            assertTrue(result is PluginHostResult.Failure)
            val error = (result as PluginHostResult.Failure).error
            assertTrue(error is PluginHostError.PinnedUnavailable)
        } finally {
            harness.close()
        }
    }

    @Test
    fun builtInDownloadCommittedByProviderHasNoStagingFile() = runBlocking {
        val staging = Files.createTempDirectory("p5b-stage").toFile()
        try {
            val harness = Harness(
                plugins = listOf(mono),
                fixtures = emptyMap(),
                builtIns = listOf(directProvider(downloadClaim = PluginHostResult.Success(true))),
                ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                    setProviderOrder(ProviderCapability.DOWNLOAD, listOf(ProviderDefaults.DIRECT_ID, ProviderDefaults.MONOCHROME_ID))
                },
            )
            try {
                val outcome = harness.dispatcher.startDownload(
                    TrackDescriptor("t1"),
                    staging,
                    preferredQuality = PluginContract.Quality.HIGH,
                ).getOrNull()
                assertEquals(ProviderDefaults.DIRECT_ID, outcome?.providerId)
                assertTrue(outcome?.committed == true)
                assertNull(outcome?.stagingFile)
            } finally {
                harness.close()
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test
    fun hedgedExternalRoutingReturnsFasterBackupBeforeSlowPrimaryFinishes() = runBlocking {
        val slow = TestPluginFixtures.discoveredPlugin("plugin.slow", displayName = "Slow")
        val fast = TestPluginFixtures.discoveredPlugin("plugin.fast", displayName = "Fast")
        val primaryStarted = CompletableDeferred<Unit>()
        val finishPrimary = CountDownLatch(1)
        val slowFixture = ExampleTonePluginFixtureBinder(
            pluginId = slow.pluginId,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { _, _ ->
                primaryStarted.complete(Unit)
                check(finishPrimary.await(5, TimeUnit.SECONDS))
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/slow",
                )
            },
        )
        val fastFixture = ExampleTonePluginFixtureBinder(
            pluginId = fast.pluginId,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { _, _ ->
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/fast",
                )
            },
        )
        val harness = Harness(
            plugins = listOf(slow, fast),
            fixtures = mapOf(slow.componentName to slowFixture, fast.componentName to fastFixture),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(slow.pluginId, fast.pluginId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 100L),
        )
        try {
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
            ).getOrNull()
            assertEquals(fast.pluginId, resolved?.providerId)
            assertEquals("https://example.invalid/fast", resolved?.streamResult?.streamUrl)
            withTimeout(2_000L) { primaryStarted.await() }
        } finally {
            finishPrimary.countDown()
            harness.close()
        }
    }

    @Test
    fun aSourceThatUsuallyNeedsLongerIsNotOvertakenAtItsUsualTime() = runBlocking {
        val usual = TestPluginFixtures.discoveredPlugin("plugin.usual", displayName = "Usual")
        val backup = TestPluginFixtures.discoveredPlugin("plugin.backup", displayName = "Backup")
        val timings = SourceTimings(null)
        repeat(3) { timings.record(usual.pluginId, lossless = false, SourceTimings.Outcome.SERVED, ms = 600L) }
        val harness = Harness(
            plugins = listOf(usual, backup),
            fixtures = mapOf(
                usual.componentName to ExampleTonePluginFixtureBinder(
                    pluginId = usual.pluginId,
                    matchResultOverride = { MatchResult(matched = true) },
                    streamResultOverride = { _, _ ->
                        Thread.sleep(400L)
                        StreamResult(
                            status = PluginContract.StreamStatus.OK,
                            transportType = PluginContract.TransportType.URL,
                            streamUrl = "https://example.invalid/usual",
                        )
                    },
                ),
                backup.componentName to okStreamFixture(backup.pluginId),
            ),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(usual.pluginId, backup.pluginId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 100L),
            sourceTimings = timings,
        )
        try {
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.HIGH),
                interactiveTap = true,
            ).getOrNull()
            assertEquals(usual.pluginId, resolved?.providerId)
            assertEquals("the second source would have fetched the song too", 0, harness.bindCount(backup.componentName))
        } finally {
            harness.close()
        }
    }

    @Test
    fun hedgedRoutingStartsNoThirdExtensionWhileTwoLookupsRun() = runBlocking {
        val first = TestPluginFixtures.discoveredPlugin("plugin.first", displayName = "First")
        val second = TestPluginFixtures.discoveredPlugin("plugin.second", displayName = "Second")
        val third = TestPluginFixtures.discoveredPlugin("plugin.third", displayName = "Third")
        val secondStarted = CompletableDeferred<Unit>()
        val finishFirst = CountDownLatch(1)
        val finishSecond = CountDownLatch(1)
        val firstFixture = ExampleTonePluginFixtureBinder(
            pluginId = first.pluginId,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { _, _ ->
                check(finishFirst.await(5, TimeUnit.SECONDS))
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/first",
                )
            },
        )
        val secondFixture = ExampleTonePluginFixtureBinder(
            pluginId = second.pluginId,
            matchResultOverride = {
                secondStarted.complete(Unit)
                check(finishSecond.await(5, TimeUnit.SECONDS))
                MatchResult(matched = false)
            },
        )
        val harness = Harness(
            plugins = listOf(first, second, third),
            fixtures = mapOf(
                first.componentName to firstFixture,
                second.componentName to secondFixture,
                third.componentName to okStreamFixture(third.pluginId),
            ),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(first.pluginId, second.pluginId, third.pluginId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 100L),
        )
        harness.dispatcher.maxParallelLookups = 2
        try {
            val resolving = async(Dispatchers.IO) {
                harness.dispatcher.resolvePlayback(
                    TrackDescriptor("t1", preferredQuality = PluginContract.Quality.LOSSLESS),
                    interactiveTap = true,
                ).getOrNull()
            }
            withTimeout(2_000L) { secondStarted.await() }
            // Several stagger times pass while the first two still work: the third waits.
            Thread.sleep(500L)
            assertEquals(0, harness.bindCount(third.componentName))
            // The second finds nothing, so the third joins at once and answers first.
            finishSecond.countDown()
            val resolved = withTimeout(3_000L) { resolving.await() }
            assertEquals(third.pluginId, resolved?.providerId)
            assertEquals(1, harness.bindCount(third.componentName))
        } finally {
            finishFirst.countDown()
            finishSecond.countDown()
            harness.close()
        }
    }

    /** An in-app lossless extension that answers after [delayMs] and counts its lookups. */
    private fun inAppLosslessSource(id: String, delayMs: Long, asked: MutableList<String>): BuiltInProvider =
        object : BuiltInProvider {
            override val providerId: String = id
            override val displayName: String = id
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)

            override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): PluginHostResult<StreamResult> {
                synchronized(asked) { asked += id }
                kotlinx.coroutines.delay(delayMs)
                return PluginHostResult.Success(
                    StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.URL,
                        streamUrl = "https://example.invalid/$id",
                    ),
                )
            }
        }

    @Test
    fun aLosslessTapAsksTheNextLosslessSourceWhileTheFirstIsStillWorking() = runBlocking {
        // A lossless extension in its own process that does not answer for 5 s, then an in-app
        // lossless extension that answers at once. Before, the in-app source waited its turn.
        val slow = TestPluginFixtures.discoveredPlugin(ProviderDefaults.ARCOD_ID, displayName = "Slow lossless")
        val finishSlow = CountDownLatch(1)
        val slowFixture = ExampleTonePluginFixtureBinder(
            pluginId = slow.pluginId,
            matchResultOverride = {
                finishSlow.await(5, TimeUnit.SECONDS)
                MatchResult(matched = true)
            },
        )
        val asked = mutableListOf<String>()
        val inApp = inAppLosslessSource("orpheon.audio.lossless.flac", 0L, asked)
        val harness = Harness(
            plugins = listOf(slow),
            fixtures = mapOf(slow.componentName to slowFixture),
            builtIns = listOf(inApp),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(slow.pluginId, inApp.providerId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 2_000L),
        )
        try {
            val started = System.nanoTime()
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", title = "One", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
            ).getOrNull()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertEquals(inApp.providerId, resolved?.providerId)
            assertTrue("the next source joined after about ${PlaybackPass.LOSSLESS_STAGGER_MS} ms: $elapsedMs ms", elapsedMs in 800L..3_000L)
        } finally {
            finishSlow.countDown()
            harness.close()
        }
    }

    @Test
    fun aLosslessTapThatFollowsTheOrderExactlyWaitsForTheFirstSource() = runBlocking {
        val asked = mutableListOf<String>()
        val first = inAppLosslessSource("orpheon.audio.lossless.flac", 1_300L, asked)
        val second = inAppLosslessSource("orpheon.community.spotiflacbridge", 0L, asked)
        val harness = Harness(
            plugins = emptyList(),
            fixtures = emptyMap(),
            builtIns = listOf(first, second),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(first.providerId, second.providerId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 2_000L),
        )
        try {
            harness.dispatcher.strictOrder = { true }
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", title = "One", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
            ).getOrNull()
            assertEquals(first.providerId, resolved?.providerId)
            assertEquals(listOf(first.providerId), asked)
        } finally {
            harness.close()
        }
    }

    @Test
    fun backgroundWorkAtLosslessGoesToTheLosslessSourceThatIsFree() = runBlocking {
        val asked = mutableListOf<String>()
        val first = inAppLosslessSource("orpheon.audio.lossless.flac", 0L, asked)
        val second = inAppLosslessSource("orpheon.community.spotiflacbridge", 0L, asked)
        val harness = Harness(
            plugins = emptyList(),
            fixtures = emptyMap(),
            builtIns = listOf(first, second),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(first.providerId, second.providerId))
            },
        )
        try {
            harness.dispatcher.backgroundSpacingMs = 10_000L
            val started = System.nanoTime()
            val served = (1..2).map { n ->
                harness.dispatcher.resolvePlayback(
                    TrackDescriptor("b$n", title = "Song $n", preferredQuality = PluginContract.Quality.LOSSLESS),
                    interactiveTap = false,
                ).getOrNull()?.providerId
            }
            // The first source was just asked and must wait 10 s, so the second song goes to the
            // other lossless source at once instead of waiting.
            assertEquals(listOf(first.providerId, second.providerId), served)
            assertTrue((System.nanoTime() - started) / 1_000_000L < 2_000L)
        } finally {
            harness.close()
        }
    }

    @Test
    fun backgroundWorkLeavesASourceAloneAfterItsServerFailsSeveralRequestsInARow() = runBlocking {
        val failing = TestPluginFixtures.discoveredPlugin("plugin.failing", displayName = "Failing")
        var calls = 0
        var serverWorks = false
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = failing.pluginId,
            matchResultOverride = {
                calls++
                if (serverWorks) {
                    MatchResult(matched = true)
                } else {
                    MatchResult(
                        matched = false,
                        error = PluginError(PluginContract.ErrorCode.ERROR_NETWORK, "Server answered HTTP 500", retryable = true),
                    )
                }
            },
            streamResultOverride = { _, _ ->
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/failing",
                )
            },
        )
        val harness = Harness(
            plugins = listOf(failing),
            fixtures = mapOf(failing.componentName to fixture),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(failing.pluginId))
            },
        )
        try {
            suspend fun background(n: Int) = harness.dispatcher.resolvePlayback(
                TrackDescriptor("s$n", title = "Song $n", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = false,
                pinnedProviderId = failing.pluginId,
            )
            repeat(SourceMemory.SERVER_FAILURE_STREAK) { background(it) }
            val askedBeforeHold = calls
            assertTrue(askedBeforeHold >= SourceMemory.SERVER_FAILURE_STREAK)
            assertTrue(harness.dispatcher.backgroundHoldRemainingMs(failing.pluginId) > 0L)
            // Background work no longer reaches the failing server.
            assertTrue(background(10) is PluginHostResult.Failure)
            assertEquals(askedBeforeHold, calls)
            // A tap still asks it, and a served track ends the hold.
            serverWorks = true
            val tapped = harness.dispatcher.resolvePlayback(
                TrackDescriptor("s11", title = "Song 11", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
                pinnedProviderId = failing.pluginId,
            ).getOrNull()
            assertEquals(failing.pluginId, tapped?.providerId)
            assertEquals(0L, harness.dispatcher.backgroundHoldRemainingMs(failing.pluginId))
            assertEquals(failing.pluginId, background(12).getOrNull()?.providerId)
        } finally {
            harness.close()
        }
    }

    @Test
    fun aBackgroundRequestThatWaitedItsTurnIsHeldBackWhenTheServerFailedMeanwhile() = runBlocking {
        val failing = TestPluginFixtures.discoveredPlugin("plugin.failing", displayName = "Failing")
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = failing.pluginId,
            matchResultOverride = {
                calls.incrementAndGet()
                MatchResult(
                    matched = false,
                    error = PluginError(PluginContract.ErrorCode.ERROR_NETWORK, "Server answered HTTP 500", retryable = true),
                )
            },
        )
        val harness = Harness(
            plugins = listOf(failing),
            fixtures = mapOf(failing.componentName to fixture),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(failing.pluginId))
            },
        )
        try {
            harness.dispatcher.backgroundSpacingMs = 400L
            suspend fun background(n: Int) = harness.dispatcher.resolvePlayback(
                TrackDescriptor("w$n", title = "Song $n", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = false,
                pinnedProviderId = failing.pluginId,
            )
            repeat(SourceMemory.SERVER_FAILURE_STREAK - 1) { background(it) }
            val asked = calls.get()
            // The last failure of the streak and one more request start together; the second
            // waits for its turn while the first fails and starts the hold.
            val both = listOf(
                async(Dispatchers.IO) { background(10) },
                async(Dispatchers.IO) { background(11) },
            )
            both.forEach { it.await() }
            assertTrue(harness.dispatcher.backgroundHoldRemainingMs(failing.pluginId) > 0L)
            val perRequest = asked / (SourceMemory.SERVER_FAILURE_STREAK - 1)
            assertEquals("only one of the two reached the server", asked + perRequest, calls.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun hedgedExternalRoutingKeepsPriorityOrderWhenPrimaryIsFast() = runBlocking {
        val first = TestPluginFixtures.discoveredPlugin("plugin.first", displayName = "First")
        val second = TestPluginFixtures.discoveredPlugin("plugin.second", displayName = "Second")
        var secondCalled = false
        val firstFixture = ExampleTonePluginFixtureBinder(
            pluginId = first.pluginId,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { _, _ ->
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/first",
                )
            },
        )
        val secondFixture = ExampleTonePluginFixtureBinder(
            pluginId = second.pluginId,
            matchResultOverride = {
                secondCalled = true
                MatchResult(matched = true)
            },
            streamResultOverride = { _, _ ->
                secondCalled = true
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/second",
                )
            },
        )
        val harness = Harness(
            plugins = listOf(first, second),
            fixtures = mapOf(first.componentName to firstFixture, second.componentName to secondFixture),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
                setProviderOrder(ProviderCapability.STREAM, listOf(first.pluginId, second.pluginId))
            },
            timeoutConfig = HostTimeoutConfig(extensionHedgeDelayMs = 500L),
        )
        try {
            val resolved = harness.dispatcher.resolvePlayback(
                TrackDescriptor("t1", preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
            ).getOrNull()
            assertEquals(first.pluginId, resolved?.providerId)
            assertFalse("Fast primary should win before hedging fires", secondCalled)
        } finally {
            harness.close()
        }
    }

    private fun okStreamFixture(pluginId: String): ExampleTonePluginFixtureBinder =
        ExampleTonePluginFixtureBinder(
            pluginId = pluginId,
            matchResultOverride = { MatchResult(matched = true) },
            streamResultOverride = { _, _ ->
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://example.invalid/ok",
                )
            },
        )

    @Test
    fun theNextSongStartsAClosedExtensionUnlessItsStreamIsKept() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin("plugin.cold", displayName = "Cold")
        val harness = Harness(
            plugins = listOf(plugin),
            fixtures = mapOf(plugin.componentName to okStreamFixture(plugin.pluginId)),
            builtIns = emptyList(),
            ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()),
        )
        try {
            val track = TrackDescriptor("t1")
            val cached = harness.dispatcher.resolvePlayback(
                track,
                interactiveTap = false,
                upNext = true,
                cachedStream = { _, _ ->
                    StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.URL,
                        streamUrl = "https://example.invalid/cached",
                    )
                },
            )
            assertEquals(plugin.pluginId, cached.getOrNull()?.providerId)
            assertEquals(0, harness.bindCount(plugin.componentName))
            val next = harness.dispatcher.resolvePlayback(track, interactiveTap = false, upNext = true)
            assertEquals(plugin.pluginId, next.getOrNull()?.providerId)
            assertEquals(1, harness.bindCount(plugin.componentName))
        } finally {
            harness.close()
        }
    }

    /** Wires a catalog, trust store, binding manager and dispatcher around fixture plugins. */
    private inner class Harness(
        plugins: List<DiscoveredPlugin>,
        fixtures: Map<android.content.ComponentName, ExampleTonePluginFixtureBinder>,
        builtIns: List<BuiltInProvider>,
        ordering: ProviderOrderingStore,
        timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
        sourceTimings: SourceTimings? = null,
    ) : AutoCloseable {
        private val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        private val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            plugins.forEach { approvePlugin(it.packageName, it.signingCertSha256, it.capabilities) }
        }
        private val bindCounts = mutableMapOf<android.content.ComponentName, Int>()
        private val connector = FakePluginServiceConnector().apply {
            fixtures.forEach { (component, fixture) ->
                register(component) {
                    synchronized(bindCounts) {
                        bindCounts[component] = (bindCounts[component] ?: 0) + 1
                    }
                    FakeServiceBindingHandle(fixture)
                }
            }
        }
        private val conditions = FakeDeviceConditionsProvider()
        private val fanOut = PlaybackObserverFanOut()
        private val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trust,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        private val registry = ProviderRegistry(catalog, trust, ordering, builtIns)
        val dispatcher = PluginDispatcher(
            registry = registry,
            bindingManager = bindingManager,
            trustStore = trust,
            catalog = catalog,
            deviceConditionsProvider = conditions,
            timeoutConfig = timeoutConfig,
            sourceTimings = sourceTimings,
        )

        fun bindCount(component: android.content.ComponentName): Int =
            synchronized(bindCounts) { bindCounts[component] ?: 0 }

        override fun close() {
            bindingManager.close()
            fanOut.close()
        }
    }
}
