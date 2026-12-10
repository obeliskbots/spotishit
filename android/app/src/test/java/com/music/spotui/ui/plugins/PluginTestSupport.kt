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
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import com.music.spotui.plugins.PluginCredentialGrants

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
    supportedQualities = ProviderQualityTiers.all.map { it.value },
)

internal fun testCatalog(vararg plugins: DiscoveredPlugin): PluginCatalog =
    PluginCatalog(MutablePluginDiscovery(plugins.toMutableList())).also { it.refresh() }

internal fun testTrust(): PluginTrustStore =
    PluginTrustStore(InMemoryPluginTrustStorage())

internal fun testOrdering(): ProviderOrderingStore =
    ProviderOrderingStore(InMemoryProviderOrderingStorage())

internal fun testDependencies(
    catalog: PluginCatalog,
    trustStore: PluginTrustStore = testTrust(),
    orderingStore: ProviderOrderingStore = testOrdering(),
    dangerousMode: DangerousModeControl? = null,
    credentialGrants: PluginCredentialGrants = InMemoryPluginCredentialGrants(),
): PluginSettingsDependencies = PluginSettingsDependencies(
    catalog = catalog,
    trustStore = trustStore,
    orderingStore = orderingStore,
    dangerousMode = dangerousMode,
    settingsRemote = UnavailableSettingsRemote,
    credentialGrants = credentialGrants,
    requestedPermissions = { listOf("android.permission.INTERNET") },
)

internal class InMemoryPluginCredentialGrants : PluginCredentialGrants {
    private val grants = mutableMapOf<String, String>()
    override fun isGranted(packageName: String, signingCertSha256: String): Boolean =
        grants[packageName]?.equals(signingCertSha256, ignoreCase = true) == true
    override fun setGranted(packageName: String, signingCertSha256: String, granted: Boolean) {
        if (granted) grants[packageName] = signingCertSha256 else grants.remove(packageName)
    }
}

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

private object UnavailableSettingsRemote : PluginSettingsRemote {
    override suspend fun settingsSchema(pluginId: String): PluginHostResult<List<SettingItem>> =
        failure(pluginId)

    override suspend fun updateBool(
        pluginId: String,
        key: String,
        value: Boolean,
    ): PluginHostResult<PluginError> = failure(pluginId)

    override suspend fun updateString(
        pluginId: String,
        key: String,
        value: String?,
    ): PluginHostResult<PluginError> = failure(pluginId)

    override suspend fun updateInt(
        pluginId: String,
        key: String,
        value: Int,
    ): PluginHostResult<PluginError> = failure(pluginId)

    override suspend fun invokeAction(
        pluginId: String,
        key: String,
    ): PluginHostResult<PluginError> = failure(pluginId)

    private fun failure(pluginId: String): PluginHostResult<Nothing> =
        PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
}
