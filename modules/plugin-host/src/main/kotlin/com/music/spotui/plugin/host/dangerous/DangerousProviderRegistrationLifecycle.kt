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

import com.music.spotui.plugin.host.registry.ProviderRegistry

/** Registers a loaded entry's declared provider and removes it before entry teardown. */
class DangerousProviderRegistrationLifecycle(
    private val registry: ProviderRegistry,
    private val delegate: DangerousPluginLifecycle,
) : DangerousPluginLifecycle {
    private val providerIds = mutableMapOf<String, String>()

    override fun onLoaded(plugin: LoadedDangerousPlugin) {
        delegate.onLoaded(plugin)
        val declaration = plugin.entry as? DangerousProviderDeclaration ?: return
        val provider = declaration.dangerousProvider()
        require(provider.providerId == plugin.plugin.pluginId) {
            "Dangerous provider ID must match the plugin manifest ID"
        }
        require(provider.capabilities.isNotEmpty() && provider.capabilities.all {
            plugin.plugin.capabilities and it.contractFlag != 0
        }) {
            "Dangerous provider capabilities must be declared in the plugin manifest"
        }
        registry.registerBuiltInProvider(provider)
        synchronized(providerIds) { providerIds[plugin.plugin.packageName] = provider.providerId }
    }

    override fun onUnloading(plugin: LoadedDangerousPlugin) {
        try {
            delegate.onUnloading(plugin)
        } finally {
            val providerId = synchronized(providerIds) { providerIds.remove(plugin.plugin.packageName) }
            if (providerId != null) registry.unregisterBuiltInProvider(providerId)
        }
    }
}
