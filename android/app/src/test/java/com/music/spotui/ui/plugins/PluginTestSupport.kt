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

import com.music.spotui.extensions.PROVIDER_QUALITY_TIERS
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore

internal fun testPlugin(
    id: String = "plugin.alpha",
    packageName: String = "com.example.$id",
    cert: String = "aa11",
    capabilities: Int = PluginContract.Capability.CAP_MEDIA_STREAM or
        PluginContract.Capability.CAP_DOWNLOAD,
    dangerous: Boolean = false,
    displayName: String = id.substringAfterLast('.'),
    version: String = "1.0",
    author: String = "Example author",
): DiscoveredPlugin = DiscoveredPlugin(
    pluginId = id,
    packageName = packageName,
    serviceClassName = "$packageName.PluginService",
    displayName = displayName,
    description = "A test plugin.",
    author = author,
    versionName = version,
    apiVersion = PluginContract.API_VERSION,
    capabilities = capabilities,
    dangerousModeRequested = dangerous,
    dangerousEntryClass = if (dangerous) "$packageName.DangerousEntry" else null,
    signingCertSha256 = cert,
    compatibility = CompatibilityResult.Compatible,
    defaultPriority = 100,
    supportedQualities = PROVIDER_QUALITY_TIERS,
)

internal fun testCatalog(vararg plugins: DiscoveredPlugin): PluginCatalog =
    PluginCatalog(MutablePluginDiscovery(plugins.toMutableList())).also { it.refresh() }

internal fun testTrust(): PluginTrustStore =
    PluginTrustStore(InMemoryPluginTrustStorage())

internal fun testOrdering(): ProviderOrderingStore =
    ProviderOrderingStore(InMemoryProviderOrderingStorage())

internal class MutablePluginDiscovery(
    var plugins: MutableList<DiscoveredPlugin>,
) : PluginDiscoverySource {
    override fun discoverInstalled(): List<DiscoveredPlugin> = plugins.toList()
}

internal class FakeDangerousModeControl(
    private val trustStore: PluginTrustStore,
) : DangerousModeControl {
    var globalEnabled: Boolean = true
    var restartRequired: Boolean = false

    override val available: Boolean = true

    override fun isGloballyEnabledForNextStart(): Boolean = globalEnabled

    override fun setGloballyEnabled(enabled: Boolean) {
        globalEnabled = enabled
    }

    override fun isRestartRequired(): Boolean = restartRequired

    override fun isApproved(plugin: DiscoveredPlugin): Boolean =
        trustStore.isDangerousModeApproved(plugin)

    override fun grant(plugin: DiscoveredPlugin): Boolean =
        trustStore.grantDangerousMode(plugin.packageName, plugin.signingCertSha256)

    override fun revoke(plugin: DiscoveredPlugin) {
        trustStore.revokeDangerousMode(plugin.packageName)
        restartRequired = true
    }
}
