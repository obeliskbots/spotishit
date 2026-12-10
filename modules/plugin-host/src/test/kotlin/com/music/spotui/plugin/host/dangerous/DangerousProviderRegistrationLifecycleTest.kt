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
package com.music.spotui.plugin.host.dangerous

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.dangerous.DangerousPluginEntry
import com.music.spotui.plugin.api.dangerous.SpotishitDangerousHost
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DangerousProviderRegistrationLifecycleTest {
    @Test
    fun registersDeclaredPlaybackAndDownloadProviderUntilEntryUnloads() {
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.dangerous.example",
            packageName = "com.music.spotui.plugin.dangerous.example",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = "ExampleEntry",
            dangerousReason = "Provides playback and download services",
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
            grantDangerousMode(plugin.packageName, plugin.signingCertSha256)
        }
        val registry = ProviderRegistry(catalog, trust, dangerousModeLoadedProvider = { true })
        val provider = object : BuiltInProvider {
            override val providerId = plugin.pluginId
            override val displayName = "Dangerous provider"
            override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        }
        val entry = TestEntry(provider)
        val loaded = LoadedDangerousPlugin(plugin, javaClass.classLoader!!, entry)
        val lifecycle = DangerousProviderRegistrationLifecycle(registry, noLifecycle())

        assertTrue(registry.getOrderedProviders(ProviderCapability.STREAM).single() is ProviderCandidate.External)
        assertTrue(registry.getOrderedProviders(ProviderCapability.DOWNLOAD).single() is ProviderCandidate.External)

        lifecycle.onLoaded(loaded)

        assertEquals(provider, (registry.getOrderedProviders(ProviderCapability.STREAM).single() as ProviderCandidate.BuiltIn).provider)
        assertEquals(provider, (registry.getOrderedProviders(ProviderCapability.DOWNLOAD).single() as ProviderCandidate.BuiltIn).provider)

        lifecycle.onUnloading(loaded)

        assertTrue(registry.getOrderedProviders(ProviderCapability.STREAM).single() is ProviderCandidate.External)
        assertTrue(registry.getOrderedProviders(ProviderCapability.DOWNLOAD).single() is ProviderCandidate.External)
    }

    @Test
    fun rejectsProviderCapabilitiesMissingFromManifest() {
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.dangerous.example",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = "ExampleEntry",
            dangerousReason = "Provides playback services",
        )
        val catalog = PluginCatalog(FakePluginDiscoverySource(listOf(plugin))).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage())
        val registry = ProviderRegistry(catalog, trust)
        val provider = object : BuiltInProvider {
            override val providerId = plugin.pluginId
            override val displayName = "Invalid provider"
            override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        }

        assertThrows(IllegalArgumentException::class.java) {
            DangerousProviderRegistrationLifecycle(registry, noLifecycle())
                .onLoaded(LoadedDangerousPlugin(plugin, javaClass.classLoader!!, TestEntry(provider)))
        }
        assertTrue(registry.getOrderedProviders(ProviderCapability.DOWNLOAD).isEmpty())
    }

    private class TestEntry(private val provider: BuiltInProvider) : DangerousPluginEntry, DangerousProviderDeclaration {
        override fun onAttachHost(host: SpotishitDangerousHost) = Unit
        override fun onDetachHost() = Unit
        override fun dangerousProvider() = provider
    }

    private fun noLifecycle() = object : DangerousPluginLifecycle {
        override fun onLoaded(plugin: LoadedDangerousPlugin) = Unit
        override fun onUnloading(plugin: LoadedDangerousPlugin) = Unit
    }
}
