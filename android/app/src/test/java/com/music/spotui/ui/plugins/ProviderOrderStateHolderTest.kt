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
package com.music.spotui.ui.plugins

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the provider order model used by the Playback and Downloads lists. */
class ProviderOrderStateHolderTest {

    private val alpha = testPlugin(id = "plugin.alpha")
    private val beta = testPlugin(id = "plugin.beta")
    private val catalog = testCatalog(alpha, beta)
    private val trust = testTrust().apply {
        approvePlugin(alpha.packageName, alpha.signingCertSha256, alpha.capabilities)
        approvePlugin(beta.packageName, beta.signingCertSha256, beta.capabilities)
    }
    private val ordering = testOrdering()
    private val holder = ProviderOrderStateHolder(catalog, trust, ordering)

    @Test
    fun playbackOrderPersistsPerCapabilityAndTier() {
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.LOSSLESS)
        val initial = ids(ProviderOrderScope.PLAYBACK)
        assertEquals(
            listOf(ProviderOrderStateHolder.DIRECT_PROVIDER_ID, alpha.pluginId, beta.pluginId),
            initial,
        )

        assertTrue(holder.move(ProviderOrderScope.PLAYBACK, 2, 0))
        val moved = listOf(beta.pluginId, ProviderOrderStateHolder.DIRECT_PROVIDER_ID, alpha.pluginId)
        assertEquals(moved, ids(ProviderOrderScope.PLAYBACK))
        assertEquals(
            moved,
            ordering.getPreferredOrder(ProviderCapability.STREAM, PluginContract.Quality.LOSSLESS),
        )

        // A different tier starts from its own default order.
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.HIGH)
        assertEquals(initial, ids(ProviderOrderScope.PLAYBACK))

        // Downloads are a separate capability and keep their own order.
        holder.setTier(ProviderOrderScope.DOWNLOADS, PluginContract.Quality.LOSSLESS)
        assertEquals(initial, ids(ProviderOrderScope.DOWNLOADS))

        // A new state holder reads the persisted lossless playback order back.
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.LOSSLESS)
        val reopened = ProviderOrderStateHolder(catalog, trust, ordering)
        reopened.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.LOSSLESS)
        assertEquals(moved, reopened.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId })
    }

    @Test
    fun directIsAlwaysPresentAndCannotBeRemoved() {
        holder.setTier(ProviderOrderScope.PLAYBACK, PluginContract.Quality.HIGH)

        val direct = holder.list(ProviderOrderScope.PLAYBACK).entries
            .firstOrNull { it.providerId == ProviderOrderStateHolder.DIRECT_PROVIDER_ID }
        assertNotNull(direct)
        assertEquals("Direct (built in)", direct?.displayName)
        assertTrue(direct?.isBuiltIn == true)
        assertFalse(direct?.removable ?: true)

        // A stale or partial saved order must not drop the built-in provider.
        ordering.setProviderOrder(
            ProviderCapability.STREAM,
            listOf(alpha.pluginId),
            PluginContract.Quality.HIGH,
        )
        holder.refresh()
        val ids = ids(ProviderOrderScope.PLAYBACK)
        assertTrue(ProviderOrderStateHolder.DIRECT_PROVIDER_ID in ids)
        assertEquals(ProviderOrderStateHolder.DIRECT_PROVIDER_ID, ids.first())

        // There is no remove operation; reordering keeps the built-in row.
        assertEquals(3, ids.size)
        assertTrue(holder.move(ProviderOrderScope.PLAYBACK, 0, 2))
        assertTrue(ProviderOrderStateHolder.DIRECT_PROVIDER_ID in ids(ProviderOrderScope.PLAYBACK))
    }

    @Test
    fun registeredDangerousPlaybackProviderAppearsAsBuiltInAndUnregisters() {
        val dangerous = testPlugin(
            id = "com.example.dangerous",
            dangerous = true,
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
        )
        val dangerousCatalog = testCatalog(dangerous)
        val dangerousTrust = testTrust().apply {
            approvePlugin(dangerous.packageName, dangerous.signingCertSha256, dangerous.capabilities)
            grantDangerousMode(dangerous.packageName, dangerous.signingCertSha256)
        }
        val dangerousOrdering = testOrdering()
        val registry = ProviderRegistry(
            catalog = dangerousCatalog,
            trustStore = dangerousTrust,
            orderingStore = dangerousOrdering,
            dangerousModeLoadedProvider = { true },
        )
        val state = ProviderOrderStateHolder(dangerousCatalog, dangerousTrust, dangerousOrdering, registry)
        assertFalse(state.list(ProviderOrderScope.PLAYBACK).entries.single { it.providerId == dangerous.pluginId }.isBuiltIn)

        registry.registerBuiltInProvider(object : BuiltInProvider {
            override val providerId = dangerous.pluginId
            override val displayName = "Embedded Web Player"
            override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        })
        state.refresh()

        val entry = state.list(ProviderOrderScope.PLAYBACK).entries.single { it.providerId == dangerous.pluginId }
        assertEquals("Embedded Web Player", entry.displayName)
        assertTrue(entry.isBuiltIn)
        assertFalse(entry.removable)

        val downloadEntry = state.list(ProviderOrderScope.DOWNLOADS).entries.single { it.providerId == dangerous.pluginId }
        assertEquals("Embedded Web Player", downloadEntry.displayName)
        assertTrue(downloadEntry.isBuiltIn)
        assertFalse(downloadEntry.removable)

        registry.unregisterBuiltInProvider(dangerous.pluginId)
        state.refresh()
        assertFalse(state.list(ProviderOrderScope.PLAYBACK).entries.single { it.providerId == dangerous.pluginId }.isBuiltIn)
        assertFalse(state.list(ProviderOrderScope.DOWNLOADS).entries.single { it.providerId == dangerous.pluginId }.isBuiltIn)
    }

    @Test
    fun disabledOrUnapprovedOrDangerousOffPluginLeavesRegistryAndOrdersAndReturnsToPreviousPosition() {
        val sandboxed = testPlugin(id = "plugin.sandboxed")
        val dangerous = testPlugin(
            id = "com.example.dangerous",
            dangerous = true,
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
        )
        val localCatalog = testCatalog(sandboxed, dangerous)
        val localTrust = testTrust().apply {
            approvePlugin(sandboxed.packageName, sandboxed.signingCertSha256, sandboxed.capabilities)
            approvePlugin(dangerous.packageName, dangerous.signingCertSha256, dangerous.capabilities)
            grantDangerousMode(dangerous.packageName, dangerous.signingCertSha256)
        }
        val localOrdering = testOrdering()
        val direct = object : BuiltInProvider {
            override val providerId = ProviderOrderStateHolder.DIRECT_PROVIDER_ID
            override val displayName = ProviderOrderStateHolder.DIRECT_DISPLAY_NAME
            override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        }
        val registry = ProviderRegistry(
            catalog = localCatalog,
            trustStore = localTrust,
            orderingStore = localOrdering,
            builtInProviders = listOf(direct),
            dangerousModeLoadedProvider = { true },
        )
        registry.registerBuiltInProvider(object : BuiltInProvider {
            override val providerId = dangerous.pluginId
            override val displayName = "Embedded Web Player"
            override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        })
        val state = ProviderOrderStateHolder(localCatalog, localTrust, localOrdering, registry)

        // Move both plugins ahead of Direct in Playback and Downloads.
        val tier = state.list(ProviderOrderScope.PLAYBACK).selectedTier
        localOrdering.setProviderOrder(
            ProviderCapability.STREAM,
            listOf(dangerous.pluginId, sandboxed.pluginId, direct.providerId),
            tier,
        )
        localOrdering.setProviderOrder(
            ProviderCapability.DOWNLOAD,
            listOf(sandboxed.pluginId, dangerous.pluginId, direct.providerId),
            tier,
        )
        state.refresh()
        assertEquals(
            listOf(dangerous.pluginId, sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(
            listOf(sandboxed.pluginId, dangerous.pluginId, direct.providerId),
            state.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId },
        )

        // Disable the Dangerous Mode plugin: it leaves registry and both orders immediately.
        localTrust.setEnabled(dangerous.packageName, false)
        state.refresh()
        assertEquals(
            listOf(sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(
            listOf(sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId },
        )
        assertEquals(
            listOf(sandboxed.pluginId, direct.providerId),
            registry.getOrderedProviders(ProviderCapability.STREAM, tier).map { it.id },
        )
        assertEquals(null, registry.findCandidate(dangerous.pluginId))

        // Re-enable it: it returns to its previous position in both orders and registry.
        localTrust.setEnabled(dangerous.packageName, true)
        state.refresh()
        assertEquals(
            listOf(dangerous.pluginId, sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(
            listOf(sandboxed.pluginId, dangerous.pluginId, direct.providerId),
            state.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId },
        )
        assertEquals(
            listOf(dangerous.pluginId, sandboxed.pluginId, direct.providerId),
            registry.getOrderedProviders(ProviderCapability.STREAM, tier).map { it.id },
        )

        // Disable the sandboxed plugin: it leaves both orders and registry, then returns to its slot.
        localTrust.setEnabled(sandboxed.packageName, false)
        state.refresh()
        assertEquals(
            listOf(dangerous.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(
            listOf(dangerous.pluginId, direct.providerId),
            state.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId },
        )
        assertEquals(null, registry.findCandidate(sandboxed.pluginId))

        localTrust.setEnabled(sandboxed.packageName, true)
        state.refresh()
        assertEquals(
            listOf(dangerous.pluginId, sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )

        // Revoke Dangerous Mode consent: leaves registry and both orders.
        localTrust.revokeDangerousMode(dangerous.packageName)
        state.refresh()
        assertEquals(
            listOf(sandboxed.pluginId, direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(null, registry.findCandidate(dangerous.pluginId))

        // Revoke approval on the sandboxed plugin: leaves registry and both orders.
        localTrust.revokeApproval(sandboxed.packageName)
        state.refresh()
        assertEquals(
            listOf(direct.providerId),
            state.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId },
        )
        assertEquals(
            listOf(direct.providerId),
            state.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId },
        )
    }

    private fun ids(scope: ProviderOrderScope): List<String> =
        holder.list(scope).entries.map { it.providerId }
}
