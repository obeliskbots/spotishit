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
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies that a source later in the order receives no prefetch offers while the sources before it
 * serve every song, because what it prepares is never played. It receives them again as soon as it
 * is needed for a song, and the first source always does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassedOverSourceTest {

    private val lossless = PluginContract.Quality.LOSSLESS
    private val capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
        PluginContract.Capability.CAP_MEDIA_STREAM or PluginContract.Capability.CAP_PREFETCH
    private val first = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.first", capabilities = capabilities).copy(apiVersion = 2)
    private val second = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.second", capabilities = capabilities).copy(apiVersion = 2)
    /** The song that the first extension does not have. */
    private var missing: String? = null
    private val firstBinder = binder(first.pluginId)
    private val secondBinder = binder(second.pluginId)
    private val script = ScriptSource()
    private var nowMs = 1_000L
    private val timings = SourceTimings(null) { nowMs++ }

    private class ScriptSource : BuiltInProvider {
        override val providerId = "orpheon.script"
        override val displayName = "Script"
        override val capabilities = setOf(ProviderCapability.STREAM)
        val offered = CopyOnWriteArrayList<String>()

        /** Lets the lookup of a song end. */
        val answer = CompletableDeferred<Unit>()

        override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): PluginHostResult<StreamResult> {
            answer.await()
            return PluginHostResult.Success(
                StreamResult(transportType = PluginContract.TransportType.URL, streamUrl = "https://example.invalid/song.flac"),
            )
        }

        override suspend fun prefetchHints(tracks: List<TrackDescriptor>, urgent: Boolean) {
            offered += tracks.map { it.title }
        }
    }

    private fun binder(id: String) =
        ExampleTonePluginFixtureBinder(
            pluginId = id,
            extraCapabilities = PluginContract.Capability.CAP_PREFETCH,
            matchResultOverride = { track ->
                if (id == first.pluginId && track.title == missing) {
                    MatchResult(matched = false, error = PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Not in the catalog"))
                } else {
                    MatchResult(matched = true, confidence = 100)
                }
            },
        )

    private fun track(name: String) =
        TrackDescriptor(name, title = name, spotifyTrackId = name.padEnd(22, 'x').take(22), preferredQuality = lossless)

    private fun ExampleTonePluginFixtureBinder.titles() = receivedPrefetchHints.flatMap { hint -> hint.tracks.map { it.title } }

    private fun run(order: List<String>, config: HostTimeoutConfig = HostTimeoutConfig(), block: suspend (PluginDispatcher) -> Unit) = runBlocking {
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            for (plugin in listOf(first, second)) approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector().apply {
            register(first.componentName) { FakeServiceBindingHandle(firstBinder) }
            register(second.componentName) { FakeServiceBindingHandle(secondBinder) }
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, order, qualityTier = lossless)
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(first, second))).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = listOf(script))
            val dispatcher = PluginDispatcher(registry, manager, trust, catalog, conditions, timeoutConfig = config, sourceTimings = timings)
            block(dispatcher)
        }
        fanOut.close()
    }

    private suspend fun PluginDispatcher.offer(vararg names: String) =
        dispatchPrefetch(names.map(::track), urgent = true, sourceContext = "queue_next", enrichIdentity = false)

    private fun serve(id: String, times: Int) =
        repeat(times) { timings.record(id, lossless = true, SourceTimings.Outcome.SERVED, 200L) }

    @Test
    fun laterSourcesGetNoOffersWhileTheFirstServesEverySong() =
        run(listOf(first.pluginId, script.providerId, second.pluginId)) { dispatcher ->
            serve(first.pluginId, SourceTimings.PASSED_OVER_SONGS - 1)
            dispatcher.offer("one")
            assertEquals(listOf("one"), script.offered)
            assertEquals(listOf("one"), secondBinder.titles())

            serve(first.pluginId, 1)
            dispatcher.offer("two", "three")
            assertEquals(listOf("one", "two", "three"), firstBinder.titles())
            assertEquals(listOf("one"), script.offered)
            assertEquals(listOf("one"), secondBinder.titles())
        }

    @Test
    fun theSourceThatPlaysASongTheFirstDoesNotHaveGetsOffersAgain() =
        run(listOf(first.pluginId, second.pluginId, script.providerId)) { dispatcher ->
            serve(first.pluginId, SourceTimings.PASSED_OVER_SONGS)
            missing = "gone"
            val played = dispatcher.resolvePlayback(track("gone"), interactiveTap = true, enrichIdentity = false)
            assertEquals(second.pluginId, played.getOrNull()?.providerId)

            dispatcher.offer("one")
            assertEquals(listOf("one"), secondBinder.titles())
            assertEquals("the source after both is still not needed", emptyList<String>(), script.offered)

            dispatcher.noteNeeded(script.providerId, lossless)
            dispatcher.offer("two")
            assertEquals("the host prepared a song from it", listOf("two"), script.offered)
        }

    @Test
    fun aStreamThatArrivesAfterTheSongStartedDoesNotCountAsNeeded() =
        run(listOf(script.providerId, first.pluginId), HostTimeoutConfig(coldHedgeDelayMs = 50L)) { dispatcher ->
            val played = dispatcher.resolvePlayback(track("one"), interactiveTap = true, enrichIdentity = false)
            assertEquals(first.pluginId, played.getOrNull()?.providerId)
            script.answer.complete(Unit)
            withTimeout(5_000L) { while (timings.summary(script.providerId, true).samples == 0) delay(10L) }

            assertEquals("it has the song", 1, timings.summary(script.providerId, true).served)
            serve(first.pluginId, SourceTimings.PASSED_OVER_SONGS - 1)
            assertTrue(timings.isPassedOver(script.providerId, lossless = true))
        }

    @Test
    fun theFirstSourceIsAlwaysOffered() = run(listOf(script.providerId, first.pluginId, second.pluginId)) { dispatcher ->
        serve(first.pluginId, SourceTimings.PASSED_OVER_SONGS)
        dispatcher.offer("one")
        assertEquals("first in the order", listOf("one"), script.offered)
        assertEquals("plays the songs the first does not have", listOf("one"), firstBinder.titles())
        assertEquals("not needed", emptyList<String>(), secondBinder.titles())
    }

    @Test
    fun tiersAreCountedApart() {
        serve(first.pluginId, SourceTimings.PASSED_OVER_SONGS)
        assertTrue(timings.isPassedOver(second.pluginId, lossless = true))
        assertFalse(timings.isPassedOver(second.pluginId, lossless = false))
        assertFalse("it serves the songs itself", timings.isPassedOver(first.pluginId, lossless = true))
    }
}
