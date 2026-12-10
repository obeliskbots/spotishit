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
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore

/**
 * The facts shown before a plugin is approved for the first time.
 */
data class PluginApprovalInfo(
    val pluginId: String,
    val packageName: String,
    val displayName: String,
    val signingFingerprint: String,
    val capabilities: List<PluginCapabilityDescription>,
    val dangerousModeRequested: Boolean,
    val alreadyApproved: Boolean,
)

/**
 * State holder for the standard approval screen.
 *
 * Approving stores the declared sandboxed capability mask with the package and signing
 * certificate. Dangerous Mode consent is never granted here.
 */
class PluginApprovalStateHolder(
    private val catalog: PluginCatalog,
    private val trustStore: PluginTrustStore,
) {
    /** Returns the approval facts for [pluginId], or `null` when it is no longer installed. */
    fun load(pluginId: String): PluginApprovalInfo? {
        val plugin = catalog.findById(pluginId) ?: return null
        val state = trustStore.approvalStateFor(plugin)
        return PluginApprovalInfo(
            pluginId = plugin.pluginId,
            packageName = plugin.packageName,
            displayName = plugin.displayName,
            signingFingerprint = plugin.signingCertSha256,
            capabilities = PluginCapabilityCatalog.forMask(
                plugin.capabilities and PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS.inv(),
            ),
            dangerousModeRequested = plugin.requestsInProcessExecution,
            alreadyApproved = state == PluginApprovalState.APPROVED_ENABLED ||
                state == PluginApprovalState.APPROVED_DISABLED,
        )
    }

    /**
     * Grants sandboxed approval and enables the plugin.
     *
     * The stored mask contains only capabilities the host understands. A plugin that requests
     * in-process execution still needs separate Dangerous Mode consent.
     */
    fun approve(pluginId: String): Boolean {
        val plugin = catalog.findById(pluginId) ?: return false
        if (!plugin.compatibility.isCompatible || plugin.signingCertSha256.isBlank()) return false
        val granted = plugin.capabilities and PluginCapabilityCatalog.knownMask and
            PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS.inv()
        trustStore.approvePlugin(
            packageName = plugin.packageName,
            signingCertSha256 = plugin.signingCertSha256,
            approvedCapabilities = granted,
            enabled = true,
        )
        return true
    }

    /** Returns the plugin descriptor used to open an approval screen. */
    fun plugin(pluginId: String): DiscoveredPlugin? = catalog.findById(pluginId)
}
