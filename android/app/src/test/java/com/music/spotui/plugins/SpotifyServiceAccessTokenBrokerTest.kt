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
package com.music.spotui.plugins

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.trust.PluginTrustStore
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyServiceAccessTokenBrokerTest {
    @Test
    fun requestRequiresApprovalCapabilityGrantAndMatchingPinAndRevokesImmediately() {
        val plugin = plugin()
        val catalog = PluginCatalog(object : PluginDiscoverySource {
            override fun discoverInstalled() = listOf(plugin)
        }).also { it.refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val grants = MemoryGrants()
        val time = 1_000L
        val broker = SpotifyServiceAccessTokenBroker(
            catalog = { catalog },
            trustStore = { trust },
            grants = grants,
            credentials = { "bearer-value" to "client-value" },
            now = { time },
        )

        assertNull(broker.request(plugin, "spotify", false))
        grants.setGranted(plugin.packageName, plugin.signingCertSha256, true)
        val token = broker.request(plugin, "spotify", false)
        assertNotNull(token)
        assertEquals("bearer-value", token?.accessToken)
        assertEquals("client-value", token?.clientToken)
        assertEquals(time + 300_000L, token?.expiresAtEpochMs)
        assertNull(broker.request(plugin, "other", false))
        assertNull(broker.request(plugin.copy(capabilities = 0), "spotify", false))
        assertNull(broker.request(plugin.copy(signingCertSha256 = "different-pin"), "spotify", false))

        val unapproved = PluginTrustStore(InMemoryPluginTrustStorage())
        val unapprovedBroker = SpotifyServiceAccessTokenBroker(
            { catalog }, { unapproved }, grants, { "bearer-value" to "client-value" },
        )
        assertNull(unapprovedBroker.request(plugin, "spotify", false))

        grants.setGranted(plugin.packageName, plugin.signingCertSha256, false)
        assertNull(broker.request(plugin, "spotify", false))
    }

    @Test
    fun hostAccountExtensionRequiresBothManifestDeclarationAndGlobalSwitch() {
        val sandboxed = DiscoveredPlugin(
            pluginId = "com.music.spotui.plugin.noteburner",
            packageName = "bundle:com.music.spotui.plugin.noteburner",
            serviceClassName = "NoteBurnerSandboxedExtension",
            displayName = "NoteBurner",
            apiVersion = PluginContract.API_VERSION,
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or PluginContract.Capability.CAP_DOWNLOAD,
            signingCertSha256 = "pin-nb",
            compatibility = CompatibilityResult.Compatible,
            isSandboxedBundle = true,
            hostAccounts = listOf("spotify"),
        )
        val undeclared = sandboxed.copy(
            pluginId = "com.music.spotui.plugin.other",
            packageName = "bundle:com.music.spotui.plugin.other",
            signingCertSha256 = "pin-other",
            hostAccounts = emptyList(),
        )
        val catalog = PluginCatalog(object : PluginDiscoverySource {
            override fun discoverInstalled() = listOf(sandboxed, undeclared)
        }).also { it.refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(sandboxed.packageName, sandboxed.signingCertSha256, sandboxed.capabilities)
            approvePlugin(undeclared.packageName, undeclared.signingCertSha256, undeclared.capabilities)
        }
        var globalAllowed = false
        val capturedExtras = mutableMapOf<String, String>()
        val broker = SpotifyServiceAccessTokenBroker(
            catalog = { catalog },
            trustStore = { trust },
            grants = MemoryGrants(),
            credentials = { "bearer-nb" to "" },
            now = { 2_000L },
            allowHostAccounts = { globalAllowed },
            sessionExtras = {
                mapOf(PluginContract.ExtraKeys.EXTENSION_AUTH_COOKIES to "sp_dc=secret-cookie")
            },
            writeExtra = { _, key, value -> capturedExtras[key] = value },
        )

        // Switch OFF by default -> denied even though manifest declared spotify.
        assertNull(broker.request(sandboxed, "spotify", false))
        assertTrue(capturedExtras.isEmpty())

        // Switch ON -> granted ONLY to extension declaring hostAccounts=["spotify"].
        globalAllowed = true
        val token = broker.request(sandboxed, "spotify", false)
        assertNotNull(token)
        assertEquals("bearer-nb", token?.accessToken)
        assertEquals("sp_dc=secret-cookie", capturedExtras[PluginContract.ExtraKeys.EXTENSION_AUTH_COOKIES])
        assertNull(broker.request(undeclared, "spotify", false))
    }

    @Test
    fun requestRequiresDeclaredAndApprovedCredentialCapabilityAndAuthMaterial() {
        val plugin = plugin()
        val catalog = PluginCatalog(object : PluginDiscoverySource {
            override fun discoverInstalled() = listOf(plugin)
        }).also { it.refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, 0)
        }
        val grants = MemoryGrants().apply {
            setGranted(plugin.packageName, plugin.signingCertSha256, true)
        }
        val noToken = SpotifyServiceAccessTokenBroker(
            { catalog }, { trust }, grants, { "" to "client-value" },
        )
        assertNull(noToken.request(plugin, "spotify", false))
        val noClientToken = SpotifyServiceAccessTokenBroker(
            { catalog }, { trust }, grants, { "bearer-value" to "" },
        )
        assertNull(noClientToken.request(plugin, "spotify", false))
    }

    @Test
    fun requestForwardsForceRefreshAndHostAccountOnlyFlags() {
        val sandboxed = DiscoveredPlugin(
            pluginId = "com.music.spotui.plugin.noteburner",
            packageName = "bundle:com.music.spotui.plugin.noteburner",
            serviceClassName = "NoteBurnerSandboxedExtension",
            displayName = "NoteBurner",
            apiVersion = PluginContract.API_VERSION,
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM,
            signingCertSha256 = "pin-nb",
            compatibility = CompatibilityResult.Compatible,
            isSandboxedBundle = true,
            hostAccounts = listOf("spotify"),
        )
        val catalog = PluginCatalog(object : PluginDiscoverySource {
            override fun discoverInstalled() = listOf(sandboxed)
        }).also { it.refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(sandboxed.packageName, sandboxed.signingCertSha256, sandboxed.capabilities)
        }
        val calls = mutableListOf<Pair<Boolean, Boolean>>()
        val broker = SpotifyServiceAccessTokenBroker(
            catalog = { catalog },
            trustStore = { trust },
            grants = MemoryGrants(),
            credentials = { "unused" to "unused" },
            allowHostAccounts = { true },
            credentialsForRequest = { forceRefresh, hostAccountOnly ->
                calls += forceRefresh to hostAccountOnly
                (if (forceRefresh) "refreshed-bearer" else "cached-bearer") to ""
            },
        )
        val first = broker.request(sandboxed, "spotify", false)
        val second = broker.request(sandboxed, "spotify", true)
        assertEquals("cached-bearer", first?.accessToken)
        assertEquals("", first?.clientToken)
        assertEquals("refreshed-bearer", second?.accessToken)
        assertEquals(listOf(false to true, true to true), calls)
    }

    private fun plugin() = DiscoveredPlugin(
        pluginId = "example.connect",
        packageName = "com.example.connect",
        serviceClassName = "com.example.connect.Service",
        displayName = "Example",
        apiVersion = PluginContract.API_VERSION,
        capabilities = PluginContract.Capability.CAP_CONNECT_DEVICES,
        signingCertSha256 = "pin-123",
        compatibility = CompatibilityResult.Compatible,
    )

    private class MemoryGrants : PluginCredentialGrants {
        private val values = mutableMapOf<String, String>()
        override fun isGranted(packageName: String, signingCertSha256: String) =
            values[packageName]?.equals(signingCertSha256, ignoreCase = true) == true
        override fun setGranted(packageName: String, signingCertSha256: String, granted: Boolean) {
            if (granted) values[packageName] = signingCertSha256 else values.remove(packageName)
        }
    }
}
