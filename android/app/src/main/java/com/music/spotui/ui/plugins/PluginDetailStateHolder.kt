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
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.host.trust.PluginApprovalState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Result of a declarative setting update.
 */
enum class PluginSettingUpdateResult {
    SAVED,
    REJECTED,
    UNAVAILABLE,
}

/**
 * One plugin's detail facts.
 */
data class PluginDetailInfo(
    val pluginId: String,
    val packageName: String,
    val displayName: String,
    val description: String,
    val author: String,
    val versionName: String,
    val apiVersion: Int,
    val mode: PluginRuntimeMode,
    val status: PluginListStatus,
    val enabled: Boolean,
    val capabilities: List<PluginCapabilityDescription>,
    val spotifyCredentialGranted: Boolean,
    val spotifyCredentialGrantAvailable: Boolean,
    val permissions: List<String>,
    val signingFingerprint: String,
    val settingsActivityAction: String?,
    val authActivityAction: String?,
    val pickerActivityAction: String?,
    val dangerousReason: String?,
    val declaredSettingsSupported: Boolean,
)

/**
 * Snapshot rendered by the plugin detail screen.
 */
data class PluginDetailState(
    val detail: PluginDetailInfo? = null,
    val settings: List<SettingItem> = emptyList(),
    val settingsLoading: Boolean = false,
    val settingsLoaded: Boolean = false,
    val settingsFailed: Boolean = false,
    val lastUpdate: PluginSettingUpdateResult? = null,
)

/**
 * State holder for the plugin detail screen.
 *
 * It loads static discovery data synchronously and asks the host for the plugin's declared
 * settings only when the plugin is enabled and declares the settings capability.
 */
class PluginDetailStateHolder(
    private val dependencies: PluginSettingsDependencies,
) {
    private val _state = MutableStateFlow(PluginDetailState())
    val state: StateFlow<PluginDetailState> = _state.asStateFlow()

    /** Loads the plugin's discovery and trust facts. */
    fun load(pluginId: String) {
        val plugin = dependencies.catalog.findById(pluginId)
        if (plugin == null) {
            _state.value = PluginDetailState()
            return
        }
        val approvalState = dependencies.trustStore.approvalStateFor(plugin)
        val item = installedPluginItem(plugin, dependencies.trustStore)
        val detail = PluginDetailInfo(
            pluginId = plugin.pluginId,
            packageName = plugin.packageName,
            displayName = plugin.displayName,
            description = plugin.description,
            author = plugin.author,
            versionName = plugin.versionName.ifBlank { plugin.versionCode.toString() },
            apiVersion = plugin.apiVersion,
            mode = item.mode,
            status = item.status,
            enabled = item.enabled,
            capabilities = PluginCapabilityCatalog.forMask(plugin.capabilities),
            spotifyCredentialGranted = dependencies.credentialGrants.isGranted(
                plugin.packageName,
                plugin.signingCertSha256,
            ),
            spotifyCredentialGrantAvailable =
                dependencies.trustStore.isPluginEnabled(plugin) &&
                    (dependencies.trustStore.approvedCapabilitiesFor(plugin) and
                        PluginContract.Capability.CAP_CONNECT_DEVICES) != 0,
            permissions = dependencies.requestedPermissions(plugin),
            signingFingerprint = plugin.signingCertSha256,
            settingsActivityAction = plugin.settingsActivityAction,
            authActivityAction = plugin.authActivityAction,
            pickerActivityAction = plugin.pickerActivityAction,
            dangerousReason = plugin.dangerousReason,
            declaredSettingsSupported = plugin.hasCapability(
                PluginContract.Capability.CAP_SETTINGS_SCHEMA,
            ),
        )
        val previous = _state.value
        _state.value = previous.copy(
            detail = detail,
            settings = if (item.enabled) previous.settings else emptyList(),
            settingsLoaded = if (item.enabled) previous.settingsLoaded else false,
            settingsFailed = if (item.enabled) previous.settingsFailed else false,
            lastUpdate = null,
        )
        if (approvalState == PluginApprovalState.PENDING_APPROVAL ||
            approvalState == PluginApprovalState.REVOKED_CERT_CHANGED
        ) {
            _state.value = _state.value.copy(settings = emptyList(), settingsLoaded = false)
        }
    }

    /** Changes the separate credential grant for the current plugin certificate. */
    suspend fun setSpotifyCredentialGrant(pluginId: String, granted: Boolean): Boolean {
        val detail = _state.value.detail?.takeIf { it.pluginId == pluginId } ?: return false
        val plugin = dependencies.catalog.findById(pluginId) ?: return false
        if (!plugin.hasCapability(PluginContract.Capability.CAP_CONNECT_DEVICES) ||
            granted && (!dependencies.trustStore.isPluginEnabled(plugin) ||
                (dependencies.trustStore.approvedCapabilitiesFor(plugin) and
                    PluginContract.Capability.CAP_CONNECT_DEVICES) == 0)
        ) return false
        dependencies.credentialGrants.setGranted(detail.packageName, detail.signingFingerprint, granted)
        _state.value = _state.value.copy(detail = detail.copy(spotifyCredentialGranted = granted))
        dependencies.notifySpotifyCredentialGrantChanged()
        return true
    }

    /** Fetches the plugin's declarative setting items from the host. */
    suspend fun loadDeclaredSettings(pluginId: String) {
        val detail = _state.value.detail
        if (detail == null || detail.pluginId != pluginId) load(pluginId)
        val current = _state.value.detail ?: return
        if (!current.enabled || !current.declaredSettingsSupported) {
            _state.value = _state.value.copy(
                settings = emptyList(),
                settingsLoading = false,
                settingsLoaded = true,
                settingsFailed = false,
            )
            return
        }
        _state.value = _state.value.copy(
            settingsLoading = true,
            settingsFailed = false,
        )
        val result = dependencies.settingsRemote.settingsSchema(pluginId)
        _state.value = if (result.isSuccess) {
            _state.value.copy(
                settings = result.getOrNull().orEmpty(),
                settingsLoading = false,
                settingsLoaded = true,
                settingsFailed = false,
            )
        } else {
            _state.value.copy(
                settings = emptyList(),
                settingsLoading = false,
                settingsLoaded = true,
                settingsFailed = true,
            )
        }
    }

    suspend fun updateBool(pluginId: String, key: String, value: Boolean): PluginSettingUpdateResult =
        finishUpdate(
            pluginId,
            dependencies.settingsRemote.updateBool(pluginId, key, value).isSuccess,
        )

    suspend fun updateString(pluginId: String, key: String, value: String?): PluginSettingUpdateResult =
        finishUpdate(
            pluginId,
            dependencies.settingsRemote.updateString(pluginId, key, value).isSuccess,
        )

    suspend fun updateInt(pluginId: String, key: String, value: Int): PluginSettingUpdateResult =
        finishUpdate(
            pluginId,
            dependencies.settingsRemote.updateInt(pluginId, key, value).isSuccess,
        )

    suspend fun invokeAction(pluginId: String, key: String): PluginSettingUpdateResult =
        finishUpdate(
            pluginId,
            dependencies.settingsRemote.invokeAction(pluginId, key).isSuccess,
        )

    private suspend fun finishUpdate(pluginId: String, success: Boolean): PluginSettingUpdateResult {
        val result = when {
            _state.value.detail?.enabled != true -> PluginSettingUpdateResult.UNAVAILABLE
            success -> PluginSettingUpdateResult.SAVED
            else -> PluginSettingUpdateResult.REJECTED
        }
        _state.value = _state.value.copy(lastUpdate = result)
        if (result == PluginSettingUpdateResult.SAVED) {
            loadDeclaredSettings(pluginId)
            com.music.spotui.extensions.ExtensionOverlays.refreshBlockCounts(pluginId)
        }
        return result
    }

    /** Removes the plugin's approval and Dangerous Mode consent. */
    fun revokeApproval(pluginId: String) {
        val detail = _state.value.detail ?: return
        dependencies.trustStore.revokeApproval(detail.packageName)
        load(pluginId)
        _state.value = _state.value.copy(settings = emptyList(), settingsLoaded = false)
    }
}
