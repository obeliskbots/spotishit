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
package com.music.spotui.plugin.host.discovery

import com.music.spotui.plugin.host.registry.ProviderDefaults
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Maintains the current discovered plugin snapshot, updated on demand and on package
 * lifecycle changes.
 */
class PluginCatalog(
    private val discoverySource: PluginDiscoverySource,
) {
    private val _plugins = MutableStateFlow<List<DiscoveredPlugin>>(emptyList())

    /** Current list of discovered plugins, ordered deterministically by [DiscoveredPlugin.pluginId]. */
    val plugins: StateFlow<List<DiscoveredPlugin>> = _plugins.asStateFlow()

    /** Re-queries [discoverySource] and publishes the updated plugin snapshot. */
    fun refresh(): List<DiscoveredPlugin> {
        val discovered = discoverySource.discoverInstalled()
            .filterNot { it.pluginId == ProviderDefaults.RETIRED_OCTAVE_ID || it.packageName == ProviderDefaults.RETIRED_OCTAVE_ID }
            .sortedWith(
                compareBy(
                    { it.pluginId },
                    { if (it.isSandboxedBundle) 0 else 1 },
                    { it.packageName },
                    { it.serviceClassName },
                ),
            )
        _plugins.value = discovered
        return discovered
    }

    /** Looks up a currently discovered plugin by [pluginId]. */
    fun findById(pluginId: String): DiscoveredPlugin? =
        _plugins.value.firstOrNull { it.pluginId == pluginId }

    /** Looks up all currently discovered plugin services belonging to [packageName]. */
    fun findByPackage(packageName: String): List<DiscoveredPlugin> =
        _plugins.value.filter { it.packageName == packageName }
}
