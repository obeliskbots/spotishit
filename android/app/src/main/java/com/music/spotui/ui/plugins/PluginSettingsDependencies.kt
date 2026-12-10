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

import android.content.Context
import android.content.pm.PackageManager
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dangerous.DangerousModeLoader
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.trust.PluginTrustStore
import com.music.spotui.plugins.PluginCredentialGrantStore
import com.music.spotui.plugins.PluginCredentialGrants

/**
 * Narrow view of the host's declarative settings dispatcher.
 *
 * Keeping this separate lets the state holders be exercised on the JVM without a bound
 * Android service.
 */
interface PluginSettingsRemote {
    suspend fun settingsSchema(pluginId: String): PluginHostResult<List<SettingItem>>
    suspend fun updateBool(pluginId: String, key: String, value: Boolean): PluginHostResult<PluginError>
    suspend fun updateString(pluginId: String, key: String, value: String?): PluginHostResult<PluginError>
    suspend fun updateInt(pluginId: String, key: String, value: Int): PluginHostResult<PluginError>
    suspend fun invokeAction(pluginId: String, key: String): PluginHostResult<PluginError>
}

/**
 * Narrow view of Dangerous Mode consent and the loader's next-start switch.
 */
interface DangerousModeControl {
    /** Whether this build has a Dangerous Mode loader configured. */
    val available: Boolean

    /** Returns the persisted device-wide switch value that will apply on the next start. */
    fun isGloballyEnabledForNextStart(): Boolean

    /** Changes the persisted device-wide switch; the current process is unaffected. */
    fun setGloballyEnabled(enabled: Boolean)

    /** Returns `true` when a loaded plugin is waiting for a restart to be unloaded. */
    fun isRestartRequired(): Boolean

    /** Returns `true` when the current signing certificate holds Dangerous Mode consent. */
    fun isApproved(plugin: DiscoveredPlugin): Boolean

    /** Records consent for the plugin's current certificate. */
    fun grant(plugin: DiscoveredPlugin): Boolean

    /** Removes consent and arranges for a loaded plugin to be unloaded on the next start. */
    fun revoke(plugin: DiscoveredPlugin)
}

/** [DangerousModeControl] backed by the host loader and trust store. */
class LoaderDangerousModeControl(
    private val loader: DangerousModeLoader,
    private val trustStore: PluginTrustStore,
    private val loadApprovedPlugins: () -> Unit = {},
) : DangerousModeControl {
    override val available: Boolean get() = true

    override fun isGloballyEnabledForNextStart(): Boolean = loader.isGloballyEnabledForNextStart()

    override fun setGloballyEnabled(enabled: Boolean) {
        loader.setGloballyEnabled(enabled)
        if (enabled) loadApprovedPlugins()
    }

    override fun isRestartRequired(): Boolean = loader.restartRequired.value

    override fun isApproved(plugin: DiscoveredPlugin): Boolean =
        trustStore.isDangerousModeApproved(plugin)

    override fun grant(plugin: DiscoveredPlugin): Boolean {
        val granted = trustStore.grantDangerousMode(plugin.packageName, plugin.signingCertSha256)
        if (granted && loader.isGloballyEnabledForNextStart()) loadApprovedPlugins()
        return granted
    }

    override fun revoke(plugin: DiscoveredPlugin) = loader.disableForPlugin(plugin.packageName)
}

/**
 * The host surfaces the Plugins screens use.
 *
 * A production instance is normally built with [fromHost]. Tests can construct one from the
 * host's in-memory storage implementations and a small fake settings remote.
 */
class PluginSettingsDependencies(
    val catalog: PluginCatalog,
    val trustStore: PluginTrustStore,
    val orderingStore: ProviderOrderingStore,
    val dangerousMode: DangerousModeControl?,
    val settingsRemote: PluginSettingsRemote,
    val credentialGrants: PluginCredentialGrants,
    val notifySpotifyCredentialGrantChanged: suspend () -> Unit = {},
    val providerRegistry: ProviderRegistry? = null,
    val requestedPermissions: (DiscoveredPlugin) -> List<String> = { emptyList() },
) {
    companion object {
        /** Builds the dependency bundle for an application-scoped [PluginHost]. */
        fun fromHost(host: PluginHost, context: Context): PluginSettingsDependencies {
            val applicationContext = context.applicationContext
            return PluginSettingsDependencies(
                catalog = host.catalog,
                trustStore = host.trustStore,
                credentialGrants = PluginCredentialGrantStore(applicationContext),
                notifySpotifyCredentialGrantChanged = {
                    host.bindingManager.notifyHostAuthenticationChanged(
                        PluginContract.ServiceId.SPOTIFY,
                        expiresAtEpochMs = 0L,
                        signedOut = false,
                    )
                },
                orderingStore = host.orderingStore,
                dangerousMode = host.dangerousLoader?.let { loader ->
                    LoaderDangerousModeControl(loader, host.trustStore, host::loadApprovedDangerousPlugins)
                },
                providerRegistry = host.registry,
                settingsRemote = object : PluginSettingsRemote {
                    override suspend fun settingsSchema(pluginId: String) =
                        host.dispatcher.getSettingsSchema(pluginId)

                    override suspend fun updateBool(pluginId: String, key: String, value: Boolean) =
                        host.dispatcher.updateSettingBool(pluginId, key, value)

                    override suspend fun updateString(pluginId: String, key: String, value: String?) =
                        host.dispatcher.updateSettingString(pluginId, key, value)

                    override suspend fun updateInt(pluginId: String, key: String, value: Int) =
                        host.dispatcher.updateSettingInt(pluginId, key, value)

                    override suspend fun invokeAction(pluginId: String, key: String) =
                        host.dispatcher.invokeSettingAction(pluginId, key)
                },
                requestedPermissions = { plugin ->
                    requestedPermissions(applicationContext, plugin.packageName)
                },
            )
        }

        private fun requestedPermissions(context: Context, packageName: String): List<String> {
            return try {
                val info = context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_PERMISSIONS,
                )
                info.requestedPermissions?.distinct()?.sorted().orEmpty()
            } catch (_: PackageManager.NameNotFoundException) {
                emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }
}
