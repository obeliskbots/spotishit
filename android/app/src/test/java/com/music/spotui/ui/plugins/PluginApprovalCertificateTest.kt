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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that a signing-certificate change is visible and disables the plugin. */
class PluginApprovalCertificateTest {

    private val original = testPlugin(id = "plugin.signed", cert = "aa11")
    private val discovery = MutablePluginDiscovery(mutableListOf(original))
    private val catalog = com.music.spotui.plugin.host.discovery.PluginCatalog(discovery)
    private val trust = testTrust()
    private val dependencies = testDependencies(catalog, trust)
    private val holder = InstalledPluginsStateHolder(dependencies)

    @Test
    fun certificateChangeRevokesApprovalAndIsShown() {
        // Start with approval for the original certificate.
        assertTrue(
            PluginApprovalStateHolder(catalog, trust).approve(original.pluginId),
        )
        holder.refresh()
        assertEquals(
            PluginListStatus.ENABLED,
            holder.item(original.pluginId)?.status,
        )

        // The package is updated with a different signer.
        discovery.plugins = mutableListOf(
            original.copy(signingCertSha256 = "bb22", versionName = "2.0"),
        )
        holder.refresh()

        val row = holder.item(original.pluginId)
        assertEquals(PluginListStatus.SIGNATURE_CHANGED, row?.status)
        assertFalse(row?.enabled == true)
        assertEquals(
            com.music.spotui.plugin.host.trust.PluginApprovalState.REVOKED_CERT_CHANGED,
            trust.approvalStateFor(discovery.plugins.first()),
        )

        // The detail state holder shows the same revoked state.
        val detail = PluginDetailStateHolder(dependencies)
        detail.load(original.pluginId)
        assertEquals(PluginListStatus.SIGNATURE_CHANGED, detail.state.value.detail?.status)
        assertFalse(detail.state.value.detail?.enabled == true)
    }

    @Test
    fun pendingPluginMustPassThroughApprovalBeforeEnable() {
        val pending = testPlugin(id = "plugin.pending", cert = "cc33")
        val pendingDiscovery = MutablePluginDiscovery(mutableListOf(pending))
        val pendingCatalog = com.music.spotui.plugin.host.discovery.PluginCatalog(pendingDiscovery)
        val pendingTrust = testTrust()
        val pendingHolder = InstalledPluginsStateHolder(
            testDependencies(pendingCatalog, pendingTrust),
        )

        assertEquals(
            PluginEnableOutcome.NEEDS_APPROVAL,
            pendingHolder.setEnabled(pending.pluginId, true),
        )
        assertTrue(
            PluginApprovalStateHolder(pendingCatalog, pendingTrust).approve(pending.pluginId),
        )
        pendingHolder.refresh()
        assertEquals(
            PluginEnableOutcome.UPDATED,
            pendingHolder.setEnabled(pending.pluginId, true),
        )
        assertEquals(PluginListStatus.ENABLED, pendingHolder.item(pending.pluginId)?.status)
    }
}
