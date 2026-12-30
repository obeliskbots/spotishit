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

import com.music.spotui.extensions.ExtensionOverlays
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The facts about an installed extension that its page shows or needs. */
data class PluginDetailInfo(
    val pluginId: String,
    val packageName: String,
    val apiVersion: Int,
    val enabled: Boolean,
    val signingFingerprint: String,
    val settingsActivityAction: String?,
    val declaresSettings: Boolean,
)

/** What an extension's page shows: its facts and the settings it declares. */
data class PluginDetailState(
    val detail: PluginDetailInfo? = null,
    val settings: List<SettingItem> = emptyList(),
)

/**
 * State of an extension's page. The facts come from the catalog of installed extensions; the
 * settings are asked from the extension itself, and only while it is enabled and declares any.
 */
class PluginDetailStateHolder(private val host: PluginHost) {
    private val _state = MutableStateFlow(PluginDetailState())
    val state: StateFlow<PluginDetailState> = _state.asStateFlow()

    /** Reads the facts of [pluginId]. The settings shown stay until they are read again. */
    fun load(pluginId: String) {
        val plugin = host.catalog.findById(pluginId)
        if (plugin == null) {
            _state.value = PluginDetailState()
            return
        }
        val enabled = host.trustStore.isPluginEnabled(plugin)
        _state.update {
            PluginDetailState(
                detail = PluginDetailInfo(
                    pluginId = plugin.pluginId,
                    packageName = plugin.packageName,
                    apiVersion = plugin.apiVersion,
                    enabled = enabled,
                    signingFingerprint = plugin.signingCertSha256,
                    settingsActivityAction = plugin.settingsActivityAction,
                    declaresSettings = plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA),
                ),
                settings = if (enabled) it.settings else emptyList(),
            )
        }
    }

    /** Asks the extension for its settings. */
    suspend fun loadDeclaredSettings(pluginId: String) {
        if (_state.value.detail?.pluginId != pluginId) load(pluginId)
        val detail = _state.value.detail ?: return
        val settings = if (detail.enabled && detail.declaresSettings) {
            host.dispatcher.getSettingsSchema(pluginId).getOrNull().orEmpty()
        } else {
            emptyList()
        }
        // Another page may have been loaded while the extension answered.
        _state.update { state ->
            if (state.detail?.pluginId == pluginId) state.copy(settings = settings) else state
        }
    }

    suspend fun updateBool(pluginId: String, key: String, value: Boolean) =
        finishUpdate(pluginId, host.dispatcher.updateSettingBool(pluginId, key, value))

    suspend fun updateString(pluginId: String, key: String, value: String?) =
        finishUpdate(pluginId, host.dispatcher.updateSettingString(pluginId, key, value))

    suspend fun updateInt(pluginId: String, key: String, value: Int) =
        finishUpdate(pluginId, host.dispatcher.updateSettingInt(pluginId, key, value))

    suspend fun invokeAction(pluginId: String, key: String) =
        finishUpdate(pluginId, host.dispatcher.invokeSettingAction(pluginId, key))

    /**
     * After an accepted change: one setting can change others, so they are read again, and a source
     * that is set up differently may have songs it did not have before.
     */
    private suspend fun finishUpdate(pluginId: String, result: PluginHostResult<*>) {
        if (!result.isSuccess || _state.value.detail?.enabled != true) return
        host.dispatcher.forgetTrackMisses(pluginId)
        loadDeclaredSettings(pluginId)
        ExtensionOverlays.refreshBlockCounts(pluginId)
    }
}
