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

import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Why a Dangerous Mode confirmation did not take effect.
 */
enum class DangerousModeError {
    CONFIRMATION_REQUIRED,
    PLUGIN_NOT_APPROVED,
    NOT_AVAILABLE,
    NOT_REQUESTED,
    UNCHANGED,
}

/**
 * Result returned when the user tries to grant Dangerous Mode.
 */
enum class DangerousModeConfirmationResult {
    GRANTED,
    CONFIRMATION_REQUIRED,
    PLUGIN_NOT_APPROVED,
    NOT_AVAILABLE,
    NOT_REQUESTED,
    UNCHANGED,
}

/**
 * Snapshot rendered by the Dangerous Mode screen.
 */
data class DangerousModeState(
    val pluginId: String = "",
    val displayName: String = "",
    val packageName: String = "",
    val signingFingerprint: String = "",
    val reason: String? = null,
    val requested: Boolean = false,
    val available: Boolean = false,
    val globalEnabledForNextStart: Boolean = false,
    val approved: Boolean = false,
    val restartRequired: Boolean = false,
    val confirmation: String = "",
    val error: DangerousModeError? = null,
) {
    /** The typed text matches the full plugin name after trimming surrounding whitespace. */
    val confirmationMatches: Boolean
        get() = displayName.isNotBlank() && confirmation.trim() == displayName.trim()

    /** The grant button stays unavailable until the exact plugin name is typed. */
    val canConfirm: Boolean
        get() = available && requested && !approved && confirmationMatches
}

/**
 * State holder for the Dangerous Mode screen.
 *
 * Consent is tied to the plugin's current signing certificate. The device-wide switch and
 * per-plugin revocation are persisted and take effect on the next process start.
 */
class DangerousModeStateHolder(
    private val catalog: PluginCatalog,
    private val trustStore: PluginTrustStore,
    private val dangerousMode: DangerousModeControl?,
) {
    private val _state = MutableStateFlow(DangerousModeState())
    val state: StateFlow<DangerousModeState> = _state.asStateFlow()

    /** Loads the plugin and the current device-wide and per-plugin state. */
    fun load(pluginId: String) {
        val plugin = catalog.findById(pluginId)
        if (plugin == null) {
            _state.value = DangerousModeState(pluginId = pluginId)
            return
        }
        val control = dangerousMode
        _state.value = DangerousModeState(
            pluginId = plugin.pluginId,
            displayName = plugin.displayName,
            packageName = plugin.packageName,
            signingFingerprint = plugin.signingCertSha256,
            reason = plugin.dangerousReason,
            requested = plugin.requestsInProcessExecution,
            available = control?.available == true,
            globalEnabledForNextStart = control?.isGloballyEnabledForNextStart() == true,
            approved = control?.isApproved(plugin)
                ?: trustStore.isDangerousModeApproved(plugin),
            restartRequired = control?.isRestartRequired() == true,
            confirmation = _state.value.confirmation.takeIf { _state.value.pluginId == pluginId }
                .orEmpty(),
            error = null,
        )
    }

    /** Updates the typed confirmation without granting anything. */
    fun updateConfirmation(value: String) {
        _state.value = _state.value.copy(
            confirmation = value,
            error = if (_state.value.error == DangerousModeError.CONFIRMATION_REQUIRED) null else _state.value.error,
        )
    }

    /**
     * Grants consent only when the user has typed the exact plugin name.
     *
     * A one-tap action cannot call this successfully because the typed text is part of the
     * persisted state holder.
     */
    fun confirm(): DangerousModeConfirmationResult {
        val state = _state.value
        val plugin = catalog.findById(state.pluginId)
            ?: return DangerousModeConfirmationResult.NOT_AVAILABLE
        val result = when {
            !plugin.requestsInProcessExecution -> DangerousModeConfirmationResult.NOT_REQUESTED
            dangerousMode?.available != true -> DangerousModeConfirmationResult.NOT_AVAILABLE
            state.approved || trustStore.isDangerousModeApproved(plugin) ->
                DangerousModeConfirmationResult.UNCHANGED
            trustStore.approvalStateFor(plugin) == PluginApprovalState.PENDING_APPROVAL ||
                trustStore.approvalStateFor(plugin) == PluginApprovalState.REVOKED_CERT_CHANGED ->
                DangerousModeConfirmationResult.PLUGIN_NOT_APPROVED
            !state.confirmationMatches ->
                DangerousModeConfirmationResult.CONFIRMATION_REQUIRED
            dangerousMode.grant(plugin) -> DangerousModeConfirmationResult.GRANTED
            else -> DangerousModeConfirmationResult.PLUGIN_NOT_APPROVED
        }
        _state.value = state.copy(
            error = when (result) {
                DangerousModeConfirmationResult.CONFIRMATION_REQUIRED ->
                    DangerousModeError.CONFIRMATION_REQUIRED
                DangerousModeConfirmationResult.PLUGIN_NOT_APPROVED ->
                    DangerousModeError.PLUGIN_NOT_APPROVED
                DangerousModeConfirmationResult.NOT_AVAILABLE -> DangerousModeError.NOT_AVAILABLE
                DangerousModeConfirmationResult.NOT_REQUESTED -> DangerousModeError.NOT_REQUESTED
                DangerousModeConfirmationResult.UNCHANGED -> DangerousModeError.UNCHANGED
                DangerousModeConfirmationResult.GRANTED -> null
            },
        )
        if (result == DangerousModeConfirmationResult.GRANTED) load(plugin.pluginId)
        return result
    }

    /** Changes the persisted device-wide switch. The current process keeps its start value. */
    fun setGlobalEnabled(enabled: Boolean): Boolean {
        val control = dangerousMode ?: return false
        if (!control.available) return false
        control.setGloballyEnabled(enabled)
        load(_state.value.pluginId)
        return true
    }

    /** Removes consent for this plugin and flags a restart when its code is loaded. */
    fun disableForPlugin(): Boolean {
        val plugin = catalog.findById(_state.value.pluginId) ?: return false
        val control = dangerousMode ?: return false
        if (!control.available) return false
        control.revoke(plugin)
        load(plugin.pluginId)
        return true
    }

    /** Returns the installed descriptor currently shown by the screen. */
    fun plugin(): DiscoveredPlugin? = catalog.findById(_state.value.pluginId)
}
