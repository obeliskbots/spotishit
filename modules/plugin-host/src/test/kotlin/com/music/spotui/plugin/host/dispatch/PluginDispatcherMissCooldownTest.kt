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
import com.music.spotui.plugin.api.v1.PluginError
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies per-track miss and lookup-budget cooldown behavior in [PluginDispatcher].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginDispatcherMissCooldownTest {

    @Test
    fun skipsAProviderForATrackItConfirmedItCannotPlayButPinsStillAsk() = runBlocking {
        val extCalls = AtomicInteger(0)
        val extPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = ProviderDefaults.NOTEBURNER_ID,
            displayName = "External Source",
        )
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = extPlugin.pluginId,
            matchResultOverride = {
                extCalls.incrementAndGet()
                MatchResult(
                    matched = false,
                    error = PluginError(
                        code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                        message = "Track unavailable",
                    ),
                )
            },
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
                listOf(extPlugin.pluginId, direct.providerId),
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
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(direct))
            val dispatcher = PluginDispatcher(registry, manager, trust, catalog, conditions)

            val likedTrack = TrackDescriptor(
                spotishitTrackId = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1|hymn for the weekend - sped up + reverb pearl",
                spotifyTrackId = "4WMdoLdaXyKO8cPjt5T0D1",
                title = "hymn for the weekend - sped up + reverb",
                preferredQuality = PluginContract.Quality.HIGH,
            )
            val playlistTrack = likedTrack.copy(
                spotishitTrackId = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1",
            )

            val first = dispatcher.resolvePlayback(likedTrack, interactiveTap = true, enrichIdentity = false)
            assertTrue(first is PluginHostResult.Success)
            assertEquals(direct.providerId, (first as PluginHostResult.Success).value.providerId)
            assertEquals(1, extCalls.get())

            // The provider answered "not found" for this track, so the next tap (from another
            // screen, same Spotify track) goes straight to the next provider.
            val second = dispatcher.resolvePlayback(playlistTrack, interactiveTap = true, enrichIdentity = false)
            assertTrue(second is PluginHostResult.Success)
            assertEquals(direct.providerId, (second as PluginHostResult.Success).value.providerId)
            assertEquals(1, extCalls.get())

            // An explicit pin asks only the pinned provider.
            val pinned = dispatcher.resolvePlayback(
                playlistTrack,
                interactiveTap = true,
                pinnedProviderId = extPlugin.pluginId,
                enrichIdentity = false,
            )
            assertTrue(pinned is PluginHostResult.Failure)
            assertEquals(2, extCalls.get())
        }
    }

    @Test
    fun aProviderThatServedDifferentAudioIsSkippedEvenAfterLaterSuccesses() = runBlocking {
        val extCalls = AtomicInteger(0)
        val extPlugin = TestPluginFixtures.discoveredPlugin(
            pluginId = ProviderDefaults.NOTEBURNER_ID,
            displayName = "External Source",
        )
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = extPlugin.pluginId,
            matchResultOverride = {
                extCalls.incrementAndGet()
                MatchResult(matched = true, providerTrackId = "asset")
            },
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
                listOf(extPlugin.pluginId, direct.providerId),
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
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(direct))
            val dispatcher = PluginDispatcher(registry, manager, trust, catalog, conditions)
            val track = TrackDescriptor(
                spotishitTrackId = "spotify:track:2geiOWcT9ivlTne5OLcBh4",
                spotifyTrackId = "2geiOWcT9ivlTne5OLcBh4",
                title = "Heat Waves - Female Version",
                preferredQuality = PluginContract.Quality.HIGH,
            )

            val first = dispatcher.resolvePlayback(track, interactiveTap = true, enrichIdentity = false)
            assertTrue(first is PluginHostResult.Success)
            assertEquals(extPlugin.pluginId, (first as PluginHostResult.Success).value.providerId)

            dispatcher.reportWrongTrack(extPlugin.pluginId, track)
            assertTrue(dispatcher.isWrongTrack(extPlugin.pluginId, track))
            val callsBefore = extCalls.get()

            // The next unpinned tap goes to the next provider without asking the extension.
            val second = dispatcher.resolvePlayback(track, interactiveTap = true, enrichIdentity = false)
            assertTrue(second is PluginHostResult.Success)
            assertEquals(direct.providerId, (second as PluginHostResult.Success).value.providerId)
            assertEquals(callsBefore, extCalls.get())

            // A pin still asks the extension, and its success does not lift the verdict.
            val pinned = dispatcher.resolvePlayback(
                track,
                interactiveTap = true,
                pinnedProviderId = extPlugin.pluginId,
                enrichIdentity = false,
            )
            assertTrue(pinned is PluginHostResult.Success)
            assertTrue(extCalls.get() > callsBefore)
            assertTrue(dispatcher.isWrongTrack(extPlugin.pluginId, track))

            dispatcher.forgetTrackMisses(extPlugin.pluginId)
            assertTrue(!dispatcher.isWrongTrack(extPlugin.pluginId, track))
        }
    }

    @Test
    fun pinnedFailuresSayWhyInsteadOfClaimingTheTrackIsMissing() {
        fun reported(code: Int, userMessage: String? = null) = com.music.spotui.plugin.host.PluginHostError.PluginReported(
            "ext",
            PluginError(code = code, message = "detail", userMessage = userMessage),
        )
        assertEquals(
            "Cyan is receiving too many requests right now",
            SourceFailures.pinnedFailureMessage("Cyan", reported(PluginContract.ErrorCode.ERROR_RATE_LIMITED)),
        )
        assertEquals(
            "Cyan could not be reached",
            SourceFailures.pinnedFailureMessage("Cyan", reported(PluginContract.ErrorCode.ERROR_NETWORK)),
        )
        assertEquals(
            "Cyan doesn't have this track",
            SourceFailures.pinnedFailureMessage("Cyan", reported(PluginContract.ErrorCode.ERROR_NOT_FOUND)),
        )
        assertEquals(
            "Sign in first",
            SourceFailures.pinnedFailureMessage("Cyan", reported(PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, "Sign in first")),
        )
    }

    @Test
    fun onlyAnswersAboutTheTrackItselfAreRemembered() {
        fun reported(code: Int, message: String, provider: String = "ext") = com.music.spotui.plugin.host.PluginHostError.PluginReported(
            provider,
            PluginError(code = code, message = message),
        )
        val now = 10_000_000_000L
        // An explicit "not found" is remembered.
        assertEquals(
            PluginDispatcher.UNAVAILABLE_NOT_FOUND_MS,
            SourceFailures.unavailabilityFor(reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Track unavailable"), null, now),
        )
        // A rate limit reported as "not found" is not.
        assertEquals(
            0L,
            SourceFailures.unavailabilityFor(reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Spotify rate limited NoteBurner"), null, now),
        )
        // Network failures and rate limits are never remembered.
        assertEquals(
            PluginDispatcher.UNAVAILABLE_NOT_FOUND_MS,
            SourceFailures.unavailabilityFor(
                reported(PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE, "No lossless version"), null, now,
            ),
        )
        assertEquals(0L, SourceFailures.unavailabilityFor(reported(PluginContract.ErrorCode.ERROR_NETWORK, "CDN HTTP 502"), now, now))
        assertEquals(0L, SourceFailures.unavailabilityFor(reported(PluginContract.ErrorCode.ERROR_RATE_LIMITED, "slow down"), now, now))
        assertEquals(
            0L,
            SourceFailures.unavailabilityFor(com.music.spotui.plugin.host.PluginHostError.Timeout("ext", "resolveStream", 3_000L), now, now),
        )
        // A sign-in refusal counts only when the provider recently served another track and the
        // request was an interactive user tap (background prefetch never persists auth refusals).
        val refusal = reported(PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, "NoteBurner needs an active Spotify session")
        assertEquals(0L, SourceFailures.unavailabilityFor(refusal, null, now))
        assertEquals(0L, SourceFailures.unavailabilityFor(refusal, now - PluginDispatcher.SESSION_PROOF_WINDOW_MS - 1, now))
        assertEquals(PluginDispatcher.UNAVAILABLE_REFUSED_MS, SourceFailures.unavailabilityFor(refusal, now - 45 * 60_000L, now))
        assertEquals(0L, SourceFailures.unavailabilityFor(refusal, now - 45 * 60_000L, now, allowAuthRefusal = false))
        val noteBurner = com.music.spotui.plugin.host.registry.ProviderDefaults.NOTEBURNER_ID
        val ambiguousMiss = reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "NoteBurner doesn't have this track", noteBurner)
        assertEquals(0L, SourceFailures.unavailabilityFor(ambiguousMiss, now, now))
        val confirmedMiss = reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Spotify has no audio asset for this track", noteBurner)
        assertEquals(PluginDispatcher.UNAVAILABLE_NOT_FOUND_MS, SourceFailures.unavailabilityFor(confirmedMiss, now, now))
    }

    @Test
    fun builtInExtensionRespectsLookupBudgetWhenUncachedAndWinsImmediatelyWhenCached() = runBlocking {
        val cachedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val prefetchedCount = AtomicInteger(0)
        val builtInExt = object : BuiltInProvider {
            override val providerId: String = "orpheon.audio.lossless.flac"
            override val displayName: String = "Lossless FLAC"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
            override fun hasCachedStream(track: TrackDescriptor): Boolean = cachedFlag.get()
            override suspend fun prefetchHints(tracks: List<TrackDescriptor>, urgent: Boolean) {
                prefetchedCount.addAndGet(tracks.size)
            }
            override suspend fun resolveStream(
                track: TrackDescriptor,
                previousMatch: MatchResult?,
            ): PluginHostResult<StreamResult> {
                if (!cachedFlag.get()) {
                    delay(100L)
                }
                return PluginHostResult.Success(
                    StreamResult(
                        transportType = PluginContract.TransportType.URL,
                        streamUrl = "https://example.invalid/track.flac",
                    ),
                )
            }
        }
        val direct = object : BuiltInProvider {
            override val providerId: String = ProviderDefaults.DIRECT_ID
            override val displayName: String = "Direct"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim> =
                PluginHostResult.Success(PlaybackClaim(providerId))
        }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage())
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(
                ProviderCapability.STREAM,
                listOf(builtInExt.providerId, direct.providerId),
                qualityTier = PluginContract.Quality.HIGH,
            )
            setProviderOrder(
                ProviderCapability.STREAM,
                listOf(builtInExt.providerId, direct.providerId),
                qualityTier = PluginContract.Quality.LOSSLESS,
            )
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(emptyList())).apply { refresh() }
        val conditions = FakeDeviceConditionsProvider()
        PluginBindingManager(
            FakePluginServiceConnector(),
            trust,
            PlaybackObserverFanOut(),
            conditions,
            mainThreadGuard = MainThreadGuard { false },
        ).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(builtInExt, direct))
            val dispatcher = PluginDispatcher(
                registry,
                manager,
                trust,
                catalog,
                conditions,
                timeoutConfig = HostTimeoutConfig(extensionLookupBudgetMs = 60L),
            )
            val track = TrackDescriptor(
                spotishitTrackId = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1",
                spotifyTrackId = "4WMdoLdaXyKO8cPjt5T0D1",
                title = "hymn",
                preferredQuality = PluginContract.Quality.HIGH,
            )

            // Uncached built-in extension on HIGH yields in 0 ms to Direct and triggers background prefetch.
            val uncached = dispatcher.resolvePlayback(track, interactiveTap = true, enrichIdentity = false)
            assertEquals(direct.providerId, (uncached as PluginHostResult.Success).value.providerId)
            var waited = 0
            while (prefetchedCount.get() == 0 && waited < 20) {
                delay(15L)
                waited++
            }
            assertTrue("Expected deferred background prefetch to be triggered", prefetchedCount.get() >= 1)

            // Lossless tier still waits in strict Play order even when uncached.
            val lossless = dispatcher.resolvePlayback(
                track.copy(preferredQuality = PluginContract.Quality.LOSSLESS),
                interactiveTap = true,
                enrichIdentity = false,
            )
            assertEquals(builtInExt.providerId, (lossless as PluginHostResult.Success).value.providerId)

            // Once cached, the built-in extension wins immediately ahead of Direct on HIGH too.
            cachedFlag.set(true)
            val cached = dispatcher.resolvePlayback(track, interactiveTap = true, enrichIdentity = false)
            assertEquals(builtInExt.providerId, (cached as PluginHostResult.Success).value.providerId)
        }
    }
}
