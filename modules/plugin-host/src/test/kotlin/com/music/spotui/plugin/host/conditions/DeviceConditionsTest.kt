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
package com.music.spotui.plugin.host.conditions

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
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceConditionsTest {

    @Test
    fun gatesPrefetchOnBatterySaverDataSaverAndMeteredNetworks() {
        assertTrue(
            DeviceConditions(
                isConnected = true,
                networkType = PluginContract.NetworkType.WIFI,
                isMetered = false,
                isDataSaverActive = false,
                isBatterySaverActive = false,
                isScreenInteractive = true,
            ).canDispatchPrefetch(urgent = false),
        )

        assertFalse(DeviceConditions(isBatterySaverActive = true).canDispatchPrefetch(urgent = true))
        assertFalse(DeviceConditions(isDataSaverActive = true).canDispatchPrefetch(urgent = true))
        assertFalse(DeviceConditions(isMetered = true, allowMeteredPrefetch = false).canDispatchPrefetch(urgent = true))
        assertFalse(DeviceConditions(isConnected = false).canDispatchPrefetch(urgent = true))
        assertFalse(DeviceConditions(isScreenInteractive = false).canDispatchPrefetch(urgent = false))
        assertTrue(DeviceConditions(isScreenInteractive = false).canDispatchPrefetch(urgent = true))
    }

    @Test
    fun dispatcherSkipsPrefetchWhenConstrainedAndPassesHintsWhenAllowed() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "org.example.prefetch",
            capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
                PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_PREFETCH,
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId)
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider(
            DeviceConditions(isBatterySaverActive = true),
        )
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
            // Battery saver active -> prefetch skipped without even binding plugin.
            assertNull(dispatcher.dispatchPrefetch(listOf(TrackDescriptor("t1")), urgent = true))
            assertFalse(bindingManager.isBound(plugin.pluginId))

            // Conditions clear -> prefetch dispatched with networkType hint.
            conditions.update(
                DeviceConditions(
                    isConnected = true,
                    networkType = PluginContract.NetworkType.WIFI,
                    isMetered = false,
                ),
            )
            val epoch1 = dispatcher.dispatchPrefetch(listOf(TrackDescriptor("t1")), urgent = true)
            assertNotNull(epoch1)
            assertEquals(1, fixture.receivedPrefetchHints.size)
            assertEquals(
                PluginContract.NetworkType.WIFI,
                fixture.receivedPrefetchHints.first().tracks.first().networkType,
            )
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }
}
