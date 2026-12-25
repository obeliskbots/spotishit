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
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies that [PluginDispatcher.dispatchPrefetch] does not deliver the same next-row hint to an
 * extension again within [PrefetchOffers.PREFETCH_HINT_REPEAT_MS], and leaves out tracks the
 * extension has refused. On the test phone a song on track repeat sent the same hint at every
 * loop, about every 3.5 minutes, and each one started the extension's process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefetchHintRepeatTest {

    @Test
    fun aRepeatedNextRowHintIsDeliveredOnceAndRefusedTracksAreLeftOut() = runBlocking {
        val base = TestPluginFixtures.exampleToneDiscovered()
        val prefetch = PluginContract.Capability.CAP_PREFETCH
        val plugin = base.copy(apiVersion = 2, capabilities = base.capabilities or prefetch)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(extraCapabilities = prefetch)
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        var now = 50_000_000L
        val clock = { now }
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions,
            mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(ProviderRegistry(catalog, trust), manager, trust, catalog, conditions,
                prefetchScheduler = ExtensionPrefetchScheduler(clockMs = clock),
                clockMs = clock,
            )
            suspend fun hintNext(vararg tracks: TrackDescriptor, urgent: Boolean = false) {
                dispatcher.dispatchPrefetch(tracks.toList(), urgent = urgent, sourceContext = "queue_next", enrichIdentity = false)
            }
            val next = TrackDescriptor("next", spotifyTrackId = "0tSrQ0P2CeT5ueFUw4VeCS")

            hintNext(next)
            assertEquals(1, fixture.receivedPrefetchHints.size)

            // The repeated song starts again 3.5 minutes later and offers the same next row.
            now += 210_000L
            hintNext(next)
            assertEquals("the same hint is not delivered again", 1, fixture.receivedPrefetchHints.size)

            // An urgent hint asks for more than the earlier one, so it is delivered once.
            now += 5_000L
            hintNext(next, urgent = true)
            assertEquals(2, fixture.receivedPrefetchHints.size)
            now += 10_000L
            hintNext(next, urgent = true)
            hintNext(next)
            assertEquals(2, fixture.receivedPrefetchHints.size)

            // After the window the hint may be delivered again.
            now += PrefetchOffers.PREFETCH_HINT_REPEAT_MS
            hintNext(next)
            assertEquals(3, fixture.receivedPrefetchHints.size)

            // A track the extension refused is left out; the other tracks of the hint still go.
            val refused = TrackDescriptor("refused", spotifyTrackId = "1aaaaaaaaaaaaaaaaaaaaa")
            val fresh = TrackDescriptor("fresh", spotifyTrackId = "2bbbbbbbbbbbbbbbbbbbbb")
            dispatcher.reportWrongTrack(plugin.pluginId, refused)
            hintNext(refused)
            assertEquals("a hint holding only a refused track is not delivered", 3, fixture.receivedPrefetchHints.size)
            hintNext(refused, fresh)
            assertEquals(4, fixture.receivedPrefetchHints.size)
            assertEquals(listOf("fresh"), fixture.receivedPrefetchHints.last().tracks.map { it.spotishitTrackId })
        }
    }

    /** Builds a dispatcher with one prefetch extension and a test clock for an F3 case. */
    private fun f3Case(
        body: suspend (
            hint: suspend (String, Boolean, List<TrackDescriptor>) -> Unit,
            advance: (Long) -> Unit,
            fixture: ExampleTonePluginFixtureBinder,
        ) -> Unit,
    ) = runBlocking {
        val base = TestPluginFixtures.exampleToneDiscovered()
        val prefetch = PluginContract.Capability.CAP_PREFETCH
        val plugin = base.copy(apiVersion = 2, capabilities = base.capabilities or prefetch)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(extraCapabilities = prefetch)
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        var now = 50_000_000L
        val clock = { now }
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions,
            mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(ProviderRegistry(catalog, trust), manager, trust, catalog, conditions,
                prefetchScheduler = ExtensionPrefetchScheduler(clockMs = clock),
                clockMs = clock,
            )
            body(
                { context, urgent, tracks ->
                    dispatcher.dispatchPrefetch(tracks, urgent = urgent, sourceContext = context, enrichIdentity = false)
                },
                { now += it },
                fixture,
            )
        }
    }

    private fun track(n: Int) = TrackDescriptor("t$n", spotifyTrackId = "${n}ccccccccccccccccccccc")

    private fun ExampleTonePluginFixtureBinder.last() =
        receivedPrefetchHints.last().let { it.sourceContext to it.tracks.map { t -> t.spotishitTrackId } }

    /**
     * Review F3: a song first offered in a visible batch is delivered again as the next row,
     * because some extensions read only next-row hints. The scheduler's own 180 s track cooldown
     * has passed by then.
     */
    @Test
    fun aVisibleTrackIsDeliveredAgainAsTheNextRow() = f3Case { hint, advance, fixture ->
        hint("queue", false, listOf(track(1), track(2), track(3)))
        assertEquals(1, fixture.receivedPrefetchHints.size)
        advance(200_000L)
        hint("queue_next", false, listOf(track(2)))
        assertEquals(2, fixture.receivedPrefetchHints.size)
        assertEquals("queue_next" to listOf("t2"), fixture.last())
    }

    /**
     * Review F3: after the queue advances, the track that was second in the next-row batch is
     * first and is delivered again, because extensions warm only the first tracks of a batch.
     */
    @Test
    fun aTrackMovingForwardInTheNextRowIsDeliveredAgain() = f3Case { hint, advance, fixture ->
        hint("queue_next", true, listOf(track(2), track(3)))
        assertEquals("queue_next" to listOf("t2", "t3"), fixture.last())
        advance(5_000L)
        hint("queue_next", true, listOf(track(3), track(4)))
        assertEquals("queue_next" to listOf("t3", "t4"), fixture.last())
    }

    /**
     * The same next row offered again, as on track repeat, stays filtered (the round 9 repeat
     * fix). This fails if the filter is dropped for next-row hints.
     */
    @Test
    fun theSameNextRowOfferedAgainIsNotDelivered() = f3Case { hint, advance, fixture ->
        hint("queue_next", false, listOf(track(3), track(4)))
        assertEquals(1, fixture.receivedPrefetchHints.size)
        advance(210_000L)
        hint("queue_next", false, listOf(track(3), track(4)))
        advance(5_000L)
        hint("queue_next", true, listOf(track(3), track(4)))
        advance(5_000L)
        hint("queue_next", true, listOf(track(3), track(4)))
        // The urgent hint asks for more than the ordinary one and is delivered once.
        assertEquals(2, fixture.receivedPrefetchHints.size)
    }
}
