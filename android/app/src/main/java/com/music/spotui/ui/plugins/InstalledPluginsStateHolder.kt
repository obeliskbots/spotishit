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

import com.music.spotui.plugin.host.trust.PluginApprovalState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * State holder for the installed plugins list.
 *
 * Discovery and certificate reconciliation run synchronously when [refresh] is called.
 * Call it from a background dispatcher when the screen opens.
 */
class InstalledPluginsStateHolder(
    private val dependencies: PluginSettingsDependencies,
) {
    private val _state = MutableStateFlow(InstalledPluginsState())
    val state: StateFlow<InstalledPluginsState> = _state.asStateFlow()

    init {
        refresh()
    }

    /** Re-queries installed plugin services and revokes approvals whose signing certificate changed. */
    fun refresh() {
        val discovered = try {
            dependencies.catalog.refresh()
        } catch (_: Throwable) {
            _state.value = _state.value.copy(discoveryFailed = true)
            return
        }
        dependencies.trustStore.reconcileWithDiscovered(discovered)
        _state.value = InstalledPluginsState(
            plugins = discovered.map { installedPluginItem(it, dependencies.trustStore) },
            discoveryFailed = false,
        )
    }

    /**
     * Applies the enable switch for [pluginId].
     *
     * Plugins without an active approval for their current certificate must pass through the
     * approval screen first.
     */
    fun setEnabled(pluginId: String, enabled: Boolean): PluginEnableOutcome {
        val plugin = dependencies.catalog.findById(pluginId) ?: return PluginEnableOutcome.UNAVAILABLE
        if (!plugin.compatibility.isCompatible) return PluginEnableOutcome.INCOMPATIBLE
        if (!plugin.isValid) return PluginEnableOutcome.UNAVAILABLE

        val approval = dependencies.trustStore.approvalStateFor(plugin)
        if (approval == PluginApprovalState.PENDING_APPROVAL ||
            approval == PluginApprovalState.REVOKED_CERT_CHANGED
        ) {
            return PluginEnableOutcome.NEEDS_APPROVAL
        }

        if (!dependencies.trustStore.setEnabled(plugin.packageName, enabled)) {
            return PluginEnableOutcome.UNAVAILABLE
        }
        _state.value = InstalledPluginsState(
            plugins = dependencies.catalog.plugins.value.map {
                installedPluginItem(it, dependencies.trustStore)
            },
            discoveryFailed = false,
        )
        return PluginEnableOutcome.UPDATED
    }

    /** Finds the current row for [pluginId]. */
    fun item(pluginId: String): InstalledPluginItem? =
        _state.value.plugins.firstOrNull { it.pluginId == pluginId }
}
