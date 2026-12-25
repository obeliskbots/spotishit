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
 * Verifies [PluginDispatcher.servesNothing]: an extension that had none of the last songs is left
 * out of background work, which would only start its process, and comes back with the first song
 * it plays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SilentSourceTest {

    private val lossless = PluginContract.Quality.LOSSLESS
    private var hasSongs = false
    private var answer = "Search failed with HTTP 404"
    private var asked = 0

    private fun track(id: String) =
        TrackDescriptor(id, title = "Song $id", spotifyTrackId = id.padEnd(22, 'x').take(22), preferredQuality = lossless)

    private fun run(block: suspend (PluginDispatcher, String, ExampleTonePluginFixtureBinder) -> Unit) = runBlocking {
        val capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM or PluginContract.Capability.CAP_PREFETCH
        val plugin = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.silent", capabilities = capabilities).copy(apiVersion = 2)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val binder = ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            extraCapabilities = PluginContract.Capability.CAP_PREFETCH,
            matchResultOverride = {
                asked++
                if (hasSongs) {
                    MatchResult(matched = true, confidence = 100)
                } else {
                    MatchResult(matched = false, error = PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, answer))
                }
            },
        )
        val connector = FakePluginServiceConnector().apply { register(plugin.componentName) { FakeServiceBindingHandle(binder) } }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(
                ProviderRegistry(catalog, trust), manager, trust, catalog, conditions, sourceTimings = SourceTimings(null),
            )
            block(dispatcher, plugin.pluginId, binder)
        }
        fanOut.close()
    }

    @Test
    fun aSourceWithoutAnyOfTheLastSongsIsLeftToTaps() = run { dispatcher, id, binder ->
        suspend fun play(name: String, tap: Boolean) =
            dispatcher.resolvePlayback(track(name), interactiveTap = tap, enrichIdentity = false).getOrNull()?.providerId
        suspend fun offer(name: String): Int {
            dispatcher.dispatchPrefetch(listOf(track(name)), urgent = true, sourceContext = "queue_next", enrichIdentity = false)
            return binder.receivedPrefetchHints.size
        }

        repeat(SourceTimings.SILENT_LOOKUPS) { play("miss$it", tap = false) }
        assertEquals(SourceTimings.SILENT_LOOKUPS, asked)
        assertTrue(dispatcher.servesNothing(id, lossless))

        play("ahead", tap = false)
        assertEquals("background work does not ask it", SourceTimings.SILENT_LOOKUPS, asked)
        assertEquals("it gets no offers", 0, offer("offered"))

        hasSongs = true
        assertEquals("a tap asks it", id, play("tapped", tap = true))
        assertFalse(dispatcher.servesNothing(id, lossless))
        assertEquals(id, play("next", tap = false))
        assertEquals(1, offer("offered later"))
    }

    /** An outage does not leave the source out of the preparation of songs when it is over. */
    @Test
    fun aSourceWhoseServerFailsIsNotOneWithoutSongs() = run { dispatcher, id, _ ->
        answer = "Search failed with HTTP 503"
        repeat(SourceTimings.SILENT_LOOKUPS) { dispatcher.resolvePlayback(track("down$it"), interactiveTap = true, enrichIdentity = false) }
        assertFalse(dispatcher.servesNothing(id, lossless))
        assertFalse("nothing is known about the song", dispatcher.isKnownUnavailable(id, track("down0")))
    }

    @Test
    fun anUpdateGivesTheSourceANewStart() = run { dispatcher, id, _ ->
        repeat(SourceTimings.SILENT_LOOKUPS) { dispatcher.resolvePlayback(track("miss$it"), interactiveTap = false, enrichIdentity = false) }
        assertTrue(dispatcher.servesNothing(id, lossless))
        dispatcher.forgetTrackMisses(id)
        assertFalse(dispatcher.servesNothing(id, lossless))
    }
}
