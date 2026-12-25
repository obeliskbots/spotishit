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

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.IMusicLibraryProvider
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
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

/** The servers from which a song of an extension with a library may play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryStreamSitesTest {
    private val plugin = TestPluginFixtures.discoveredPlugin(
        pluginId = "plugin.library",
        capabilities = PluginContract.Capability.CAP_LIBRARY,
    ).copy(allowedSites = listOf("nas.example", "music.example"), listenerSites = true)

    @Test
    fun aSiteOnTheLocalNetworkPlaysOnlyWhileThatIsAllowed() {
        assertEquals("played", play("https://nas.example/song.flac", localRefused = false))
        assertEquals(LocalNetworkAccess.REFUSED, play("https://nas.example/song.flac", localRefused = true))
        assertEquals("other sites go on", "played", play("https://music.example/song.flac", localRefused = true))
    }

    @Test
    fun aServerTheListenerAddedPlaysInEveryMode() {
        assertEquals("played", play("https://nas.example/song.flac", localRefused = true, added = listOf("nas.example")))
    }

    private fun play(address: String, localRefused: Boolean, added: List<String> = emptyList()): String = runBlocking {
        val library = object : IMusicLibraryProvider.Default() {
            override fun resolveLibraryTrack(trackId: String, request: Bundle) =
                StreamResult(status = PluginContract.StreamStatus.OK, streamUrl = address)
        }
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(
            pluginId = plugin.pluginId,
            extraCapabilities = PluginContract.Capability.CAP_LIBRARY,
            libraryProviderOverride = library,
        )
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val dispatcher = PluginDispatcher(
                ProviderRegistry(catalog, trust),
                manager,
                trust,
                catalog,
                conditions,
                listenerSites = { added },
                refusesLocal = { host -> localRefused && host == "nas.example" },
            )
            when (val result = dispatcher.resolveLibraryTrack(plugin.pluginId, "1", Bundle())) {
                is PluginHostResult.Success -> "played"
                is PluginHostResult.Failure -> result.error.message
            }
        }
    }
}
