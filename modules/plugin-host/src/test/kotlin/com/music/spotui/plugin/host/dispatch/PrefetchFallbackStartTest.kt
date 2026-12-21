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

    private fun run(startsFallbacks: Boolean, block: suspend (Fixture) -> Unit) = runBlocking {
        val first = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.prefetch.first", capabilities = capabilities)
            .copy(apiVersion = 2, defaultPriority = 2)
        val second = TestPluginFixtures.discoveredPlugin(pluginId = "plugin.prefetch.second", capabilities = capabilities)
            .copy(apiVersion = 2, defaultPriority = 1)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(first.packageName, first.signingCertSha256, first.capabilities)
            approvePlugin(second.packageName, second.signingCertSha256, second.capabilities)
        }
        val firstBinder = ExampleTonePluginFixtureBinder(pluginId = first.pluginId, defaultPriority = 2, extraCapabilities = prefetch)
        val secondBinder = ExampleTonePluginFixtureBinder(pluginId = second.pluginId, defaultPriority = 1, extraCapabilities = prefetch)
        val connector = FakePluginServiceConnector().apply {
            register(first.componentName) { FakeServiceBindingHandle(firstBinder) }
            register(second.componentName) { FakeServiceBindingHandle(secondBinder) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(first, second))).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(ProviderRegistry(catalog, trust), manager, trust, catalog, conditions)
            dispatcher.prefetchStartsFallbacks = startsFallbacks
            block(Fixture(dispatcher, manager, first.pluginId, second.pluginId, firstBinder, secondBinder) { manager.acquireSession(second) })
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

    @Test
    fun byDefaultAnOfferStartsBothExtensions() = run(startsFallbacks = true) { f ->
        f.dispatcher.dispatchPrefetch(listOf(track("next-one")), urgent = true, sourceContext = "queue_next", enrichIdentity = false)

        assertTrue(f.manager.isBound(f.firstId))
        assertTrue(f.manager.isBound(f.secondId))
        assertEquals(1, f.secondBinder.receivedPrefetchHints.size)
    }
}
