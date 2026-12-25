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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies [PluginDispatcher.prefetchStartsFallbacks]: when the host turns it off, a prefetch offer
 * starts only the first eligible extension, and the extension after it receives hints only while
 * it is already running. Each extension runs in its own process, so a prefetch offer then never
 * starts a second one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefetchFallbackStartTest {

    private val prefetch = PluginContract.Capability.CAP_PREFETCH
    private val capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
        PluginContract.Capability.CAP_MEDIA_STREAM or prefetch

    private var now = 50_000_000L

    private fun run(startsFallbacks: Boolean, firstPrepares: Boolean = true, block: suspend (Fixture) -> Unit) = runBlocking {
        val firstCapabilities = if (firstPrepares) capabilities else capabilities and prefetch.inv()
        val first = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.prefetch.first", capabilities = firstCapabilities)
            .copy(apiVersion = 2, defaultPriority = 2)
        val second = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.prefetch.second", capabilities = capabilities)
            .copy(apiVersion = 2, defaultPriority = 1)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(first.packageName, first.signingCertSha256, first.capabilities)
            approvePlugin(second.packageName, second.signingCertSha256, second.capabilities)
        }
        val firstBinder = ExampleTonePluginFixtureBinder(pluginId = first.pluginId, defaultPriority = 2, extraCapabilities = prefetch)
        val secondBinder = ExampleTonePluginFixtureBinder(pluginId = second.pluginId, defaultPriority = 1, extraCapabilities = prefetch)
        var firstStarting: suspend () -> Unit = {}
        val connector = FakePluginServiceConnector().apply {
            register(first.componentName) {
                runBlocking { firstStarting() }
                FakeServiceBindingHandle(firstBinder)
            }
            register(second.componentName) { FakeServiceBindingHandle(secondBinder) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(first, second))).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(
                ProviderRegistry(catalog, trust), manager, trust, catalog, conditions,
                prefetchScheduler = ExtensionPrefetchScheduler(clockMs = ::now),
                clockMs = ::now,
            )
            dispatcher.prefetchStartsFallbacks = startsFallbacks
            block(
                Fixture(dispatcher, manager, first.pluginId, second.pluginId, firstBinder, secondBinder, { firstStarting = it }) {
                    manager.acquireSession(second)
                },
            )
        }
        fanOut.close()
    }

    private class Fixture(
        val dispatcher: PluginDispatcher,
        val manager: PluginBindingManager,
        val firstId: String,
        val secondId: String,
        val firstBinder: ExampleTonePluginFixtureBinder,
        val secondBinder: ExampleTonePluginFixtureBinder,
        /** Sets what happens while the first extension starts. */
        val beforeFirstBinds: (suspend () -> Unit) -> Unit,
        val bindSecond: suspend () -> Unit,
    )

    private fun track(id: String) = TrackDescriptor(id, spotifyTrackId = id.padEnd(22, 'x').take(22))

    @Test
    fun anOfferStartsOnlyTheFirstExtensionWhenFallbacksAreNotStarted() = run(startsFallbacks = false) { f ->
        // An urgent (queue) offer goes to two extensions.
        f.dispatcher.dispatchPrefetch(listOf(track("next-one")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)

        assertTrue("the first extension is started for the offer", f.manager.isBound(f.firstId))
        assertEquals(1, f.firstBinder.receivedPrefetchHints.size)
        assertFalse("the second extension is not started for a prefetch offer", f.manager.isBound(f.secondId))
        assertEquals(0, f.secondBinder.receivedPrefetchHints.size)

        // Once the second extension runs (a tap needed it), it receives the next offer as well.
        f.bindSecond()
        f.dispatcher.dispatchPrefetch(listOf(track("next-two")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
        assertEquals(1, f.secondBinder.receivedPrefetchHints.size)
    }

    /** The next song is offered when a song starts and again shortly before its end, in another context. */
    @Test
    fun aRunningFallbackIsOfferedTheNextSongOnce() = run(startsFallbacks = false) { f ->
        f.bindSecond()
        suspend fun offer(context: String, vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = true, sourceContext = context, enrichIdentity = false)

        offer("queue_next", "next", "later")
        now += 60_000L
        offer("queue", "next")
        assertEquals("the first source may try again", 2, f.firstBinder.receivedPrefetchHints.size)
        assertEquals(listOf("next", "later"), f.secondBinder.receivedPrefetchHints.single().tracks.map { it.spotishitTrackId })

        // The song after it was only announced so far.
        offer("queue", "later")
        assertEquals("later", f.secondBinder.receivedPrefetchHints.last().tracks.single().spotishitTrackId)
    }

    @Test
    fun tracksThatOpenFromTheCacheAreNotOfferedButTheExtensionStarts() = run(startsFallbacks = false) { f ->
        f.dispatcher.opensFromCache = { pluginId, track -> pluginId == f.firstId && track.spotishitTrackId.startsWith("cached") }
        suspend fun offer(vararg ids: String, urgent: Boolean = false) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = urgent, sourceContext = "queue", enrichIdentity = false)

        offer("cached-one", "cached-two")
        assertTrue("the extension runs, as it does for any offer", f.manager.isBound(f.firstId))
        assertEquals(0, f.firstBinder.receivedPrefetchHints.size)

        offer("cached-one", "new")
        assertEquals(listOf("new"), f.firstBinder.receivedPrefetchHints.single().tracks.map { it.spotishitTrackId })

        // The next song of the queue is prepared whole, whatever is cached of it.
        offer("cached-three", urgent = true)
        assertEquals("cached-three", f.firstBinder.receivedPrefetchHints.last().tracks.single().spotishitTrackId)
    }

    /** An extension that prepares nothing still serves the songs, so the one after it is only a fallback. */
    @Test
    fun theExtensionAfterOneThatPreparesNothingIsAFallback() = run(startsFallbacks = false, firstPrepares = false) { f ->
        f.dispatcher.dispatchPrefetch(listOf(track("next-one")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
        assertFalse("it is not started for songs the first one plays", f.manager.isBound(f.secondId))

        f.bindSecond()
        f.dispatcher.dispatchPrefetch(listOf(track("next-two")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
        assertEquals("while it runs it prepares the next song", 1, f.secondBinder.receivedPrefetchHints.size)
    }

    @Test
    fun aSongWithASourceOfItsOwnIsOfferedOnlyToThatSource() = run(startsFallbacks = false) { f ->
        f.dispatcher.dispatchPrefetch(
            listOf(track("chosen")), urgent = true, sourceContext = "queue_next", enrichIdentity = false, pinnedProviderId = f.secondId,
        )
        assertEquals(0, f.firstBinder.receivedPrefetchHints.size)
        assertEquals("chosen", f.secondBinder.receivedPrefetchHints.single().tracks.single().spotishitTrackId)
    }

    @Test
    fun anExtensionThatPreparesWholeSongsGetsAsManyAsItCanKeep() = run(startsFallbacks = false) { f ->
        var room = 2
        f.dispatcher.preparedSongRoom = { room }
        suspend fun offer(context: String, vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = false, sourceContext = context, enrichIdentity = false)
        fun offered() = f.firstBinder.receivedPrefetchHints.flatMap { hint -> hint.tracks.map { it.spotishitTrackId } }

        offer("queue", "one", "two", "three")
        assertEquals(listOf("one", "two"), offered())

        room = 0
        offer("queue", "four")
        assertEquals("no row of a list while its folder is full", listOf("one", "two"), offered())
        offer("queue_next", "next", "later")
        assertEquals("but always the song that plays next", listOf("one", "two", "next"), offered())
    }

    /** The app left the screen while nothing plays. */
    @Test
    fun endedOffersAreCancelledInRunningExtensionsAndCanBeMadeAgain() = run(startsFallbacks = false) { f ->
        suspend fun offer(id: String) =
            f.dispatcher.dispatchPrefetch(listOf(track(id)), urgent = true, sourceContext = "queue", enrichIdentity = false)
        offer("one")
        val epoch = f.firstBinder.receivedPrefetchHints.single().epoch

        f.dispatcher.cancelAllPrefetches()
        assertEquals(listOf(epoch), f.firstBinder.cancelledEpochs)
        assertFalse("no extension is started to cancel its work", f.manager.isBound(f.secondId))

        now += 10_000L
        offer("one")
        assertEquals("the listener is back", 2, f.firstBinder.receivedPrefetchHints.size)
        assertTrue("the new offer is not one of those that ended", f.firstBinder.receivedPrefetchHints.last().epoch > epoch)
    }

    /** Rows on screen are not urgent, and the schedule lets the same row through only every few minutes. */
    @Test
    fun rowsAreOfferedAgainStraightAfterTheirOffersEnded() = run(startsFallbacks = false) { f ->
        suspend fun offerRow() =
            f.dispatcher.dispatchPrefetch(listOf(track("row")), urgent = false, sourceContext = "queue", enrichIdentity = false)
        offerRow()
        f.dispatcher.cancelAllPrefetches()

        now += 10_000L
        offerRow()
        assertEquals("the listener is back", 2, f.firstBinder.receivedPrefetchHints.size)
    }

    /** The app was left while the extension still started for the offer. */
    @Test
    fun anOfferThatEndsWhileItsExtensionStartsIsNotDelivered() = run(startsFallbacks = false) { f ->
        suspend fun offerRow() =
            f.dispatcher.dispatchPrefetch(listOf(track("row")), urgent = false, sourceContext = "queue", enrichIdentity = false)
        f.beforeFirstBinds { f.dispatcher.cancelAllPrefetches() }
        offerRow()
        assertTrue(f.manager.isBound(f.firstId))
        assertEquals("nothing is prepared for a hidden list", 0, f.firstBinder.receivedPrefetchHints.size)

        f.beforeFirstBinds { }
        now += 10_000L
        offerRow()
        assertEquals("the listener is back", 1, f.firstBinder.receivedPrefetchHints.size)
    }

    /** An extension prepares the first song of a "queue_next" hint to its end, as the one that plays next. */
    @Test
    fun onlyTheSongThatPlaysNextLeadsAHintForIt() = run(startsFallbacks = false) { f ->
        suspend fun offer(vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
        fun last() = f.firstBinder.receivedPrefetchHints.last().let { hint -> hint.sourceContext to hint.tracks.map { it.spotishitTrackId } }

        offer("next", "later")
        assertEquals("queue_next" to listOf("next", "later"), last())

        now += 60_000L
        offer("next", "added", "later")
        assertEquals("a song that was added behind the next one", "queue" to listOf("added"), last())

        now += 60_000L
        offer("added", "later")
        assertEquals("it plays next now", "queue_next" to listOf("added"), last())
    }

    /** The schedule lets a song through once in a few minutes, so a skip leaves the next song out of the offer. */
    @Test
    fun aSongBehindANextOneThatWasLeftOutIsStillOfferedAsTheNextOne() = run(startsFallbacks = false) { f ->
        suspend fun offer(vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = false, sourceContext = "queue_next", enrichIdentity = false)
        fun last() = f.firstBinder.receivedPrefetchHints.last().let { hint -> hint.sourceContext to hint.tracks.map { it.spotishitTrackId } }

        offer("one", "two")
        now += 10_000L
        offer("two", "three")
        assertEquals("three plays after two", "queue" to listOf("three"), last())

        now += 200_000L
        offer("three")
        assertEquals("queue_next" to listOf("three"), last())
    }

    @Test
    fun aFullFolderGetsTheNextSongButNotTheOnesAfterIt() = run(startsFallbacks = false) { f ->
        f.dispatcher.preparedSongRoom = { 0 }
        suspend fun offer(vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
        fun offered() = f.firstBinder.receivedPrefetchHints.flatMap { hint -> hint.tracks.map { it.spotishitTrackId } }

        f.dispatcher.dispatchPrefetch(listOf(track("row")), urgent = false, sourceContext = "queue", enrichIdentity = false)
        offer("next", "second", "third")
        now += 60_000L
        // The queue is offered again when Now Playing opens.
        offer("next", "second", "third")
        assertEquals(listOf("row", "next"), offered())
    }

    /** One row shows how an extension prepares songs, also when only played songs lie in its folder. */
    @Test
    fun aFullFolderStillGetsARowNowAndThen() = run(startsFallbacks = false) { f ->
        f.dispatcher.preparedSongRoom = { 0 }
        suspend fun offer(vararg ids: String) =
            f.dispatcher.dispatchPrefetch(ids.map(::track), urgent = false, sourceContext = "queue", enrichIdentity = false)
        fun offered() = f.firstBinder.receivedPrefetchHints.flatMap { hint -> hint.tracks.map { it.spotishitTrackId } }

        offer("one", "two")
        offer("three")
        assertEquals(listOf("one"), offered())
        now += PrefetchOffers.ROW_EVERY_MS
        offer("four", "five")
        assertEquals(listOf("one", "four"), offered())
    }

    @Test
    fun byDefaultAnOfferStartsBothExtensions() = run(startsFallbacks = true) { f ->
        f.dispatcher.dispatchPrefetch(listOf(track("next-one")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)

        assertTrue(f.manager.isBound(f.firstId))
        assertTrue(f.manager.isBound(f.secondId))
        assertEquals(1, f.secondBinder.receivedPrefetchHints.size)
    }
}
