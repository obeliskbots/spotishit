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
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.IDownloadProvider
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
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A download whose extension process ends in the middle of the transfer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadProcessEndTest {

    /** The song stood still for the whole time that a slow transfer is given. */
    @Test
    fun theTransferEndsWithTheProcess() = runBlocking {
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "plugin.ends",
            capabilities = PluginContract.Capability.CAP_DOWNLOAD,
        )
        lateinit var handle: FakeServiceBindingHandle
        val provider = object : IDownloadProvider.Stub() {
            override fun canDownload(track: TrackDescriptor): Boolean = true

            override fun startDownload(request: DownloadRequest, callback: IDownloadCallback) {
                callback.onProgress(request.requestId, 10L, 100L)
                Thread {
                    Thread.sleep(150L)
                    handle.simulateDeath()
                }.start()
            }

            override fun cancelDownload(requestId: String) = Unit
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.DOWNLOAD, listOf(plugin.pluginId))
        }
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(
                ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId, downloadProviderOverride = provider),
            ).also { handle = it }
        }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val timeoutConfig = HostTimeoutConfig()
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
        val stagingDir = kotlin.io.path.createTempDirectory("spotishit-dl-end").toFile()
        try {
            val outcome = withTimeout(10_000L) {
                dispatcher.startDownload(track = TrackDescriptor("track", title = "Song"), stagingDir = stagingDir)
            }
            val error = (outcome as PluginHostResult.Failure).error as PluginHostError.AllProvidersFailed
            assertTrue("${error.attempts}", error.attempts.single().error is PluginHostError.RemoteDead)
            assertTrue("no part of the file stays", stagingDir.list()!!.isEmpty())
        } finally {
            stagingDir.deleteRecursively()
            bindingManager.close()
            fanOut.close()
        }
    }
}
