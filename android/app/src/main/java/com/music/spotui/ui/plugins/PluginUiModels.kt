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
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore

/**
 * How a plugin's code will run if the user enables it.
 */
enum class PluginRuntimeMode {
    /** The plugin runs in its own Android process and talks to Spotishit over Binder. */
    SANDBOXED,

    /** The plugin requested in-process execution and the user approved it for the current certificate. */
    DANGEROUS_MODE,

    /** The plugin requested in-process execution but has not received Dangerous Mode consent. */
    DANGEROUS_MODE_PENDING,
}

/**
 * Trust and compatibility state shown next to an installed plugin.
 */
enum class PluginListStatus {
    ENABLED,
    DISABLED,
    NEEDS_APPROVAL,
    INCOMPATIBLE_API,
    SIGNATURE_CHANGED,
    UNAVAILABLE,
}

/**
 * One installed plugin row.
 */
data class InstalledPluginItem(
    val pluginId: String,
    val packageName: String,
    val displayName: String,
    val versionName: String,
    val author: String,
    val mode: PluginRuntimeMode,
    val status: PluginListStatus,
    val enabled: Boolean,
    val canToggle: Boolean,
    val requestsDangerousMode: Boolean,
)

/**
 * Snapshot rendered by the installed plugins screen.
 */
data class InstalledPluginsState(
    val plugins: List<InstalledPluginItem> = emptyList(),
    val discoveryFailed: Boolean = false,
)

/**
 * Result of changing an installed plugin's enable switch.
 */
enum class PluginEnableOutcome {
    UPDATED,

    /** The plugin must be reviewed on the approval screen before it can be enabled. */
    NEEDS_APPROVAL,

    /** The plugin targets an API version the host cannot run. */
    INCOMPATIBLE,

    /** The plugin could not be found or its stored approval could not be changed. */
    UNAVAILABLE,
}

/**
 * Human-readable description of a capability bit declared by a plugin.
 *
 * [titleKey] and [detailKey] are English keys passed to `Lang`.
 */
data class PluginCapabilityDescription(
    val flag: Int,
    val titleKey: String,
    val detailKey: String,
)

/**
 * Capability labels used by every Plugins screen.
 */
object PluginCapabilityCatalog {
    /** All capability bits in display order. */
    val all: List<PluginCapabilityDescription> = listOf(
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_MEDIA_MATCH,
            "Finds tracks",
            "Matches a Spotishit track to the plugin's catalog.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_MEDIA_STREAM,
            "Plays audio",
            "Provides audio streams for playback.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PREFETCH,
            "Prepares upcoming tracks",
            "Fetches audio or metadata ahead of playback.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_DOWNLOAD,
            "Downloads music",
            "Saves tracks for offline listening.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_LYRICS,
            "Provides lyrics",
            "Supplies lyrics for the current track.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_CONNECT_DEVICES,
            "Remote playback devices",
            "Lists and controls playback on other devices.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PLAYBACK_OBSERVER,
            "Observes playback",
            "Receives changes to the current track and playback state.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_REMOTE_CONTROL,
            "Controls playback",
            "Can play, pause, seek and skip.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_SETTINGS_SCHEMA,
            "Declares settings",
            "Provides settings that Spotishit renders on the plugin's detail screen.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_SETTINGS_ACTIVITY,
            "Opens its settings screen",
            "Provides its own settings activity.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_AUTH_ACTIVITY,
            "Opens a sign-in screen",
            "Provides an activity for signing in or managing an account.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PICKER_ACTIVITY,
            "Chooses a source",
            "Offers an alternative source for a track.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            "Runs inside Spotishit",
            "Requests in-process execution with access to Spotishit data and network.",
        ),
    )

    /** Returns the descriptions for every bit set in [mask], in catalog order. */
    fun forMask(mask: Int): List<PluginCapabilityDescription> =
        all.filter { (mask and it.flag) != 0 }

    /** Returns every known capability flag; used to reject unknown manifest bits from a grant. */
    val knownMask: Int = all.fold(0) { result, item -> result or item.flag }
}

/** Builds the list row for [plugin] from the host's current trust record. */
internal fun installedPluginItem(
    plugin: DiscoveredPlugin,
    trustStore: PluginTrustStore,
): InstalledPluginItem {
    val approvalState = trustStore.approvalStateFor(plugin)
    val status = when {
        !plugin.compatibility.isCompatible -> PluginListStatus.INCOMPATIBLE_API
        plugin.validationErrors.isNotEmpty() || plugin.signingCertSha256.isBlank() ->
            PluginListStatus.UNAVAILABLE
        approvalState == PluginApprovalState.REVOKED_CERT_CHANGED ->
            PluginListStatus.SIGNATURE_CHANGED
        approvalState == PluginApprovalState.PENDING_APPROVAL ->
            PluginListStatus.NEEDS_APPROVAL
        trustStore.isPluginEnabled(plugin) ->
            PluginListStatus.ENABLED
        else ->
            PluginListStatus.DISABLED
    }
    val dangerousApproved = trustStore.isDangerousModeApproved(plugin)
    val mode = when {
        !plugin.requestsInProcessExecution -> PluginRuntimeMode.SANDBOXED
        dangerousApproved -> PluginRuntimeMode.DANGEROUS_MODE
        else -> PluginRuntimeMode.DANGEROUS_MODE_PENDING
    }
    return InstalledPluginItem(
        pluginId = plugin.pluginId,
        packageName = plugin.packageName,
        displayName = plugin.displayName,
        versionName = plugin.versionName.ifBlank { plugin.versionCode.toString() },
        author = plugin.author,
        mode = mode,
        status = status,
        enabled = trustStore.isPluginEnabled(plugin),
        canToggle = status != PluginListStatus.INCOMPATIBLE_API &&
            status != PluginListStatus.UNAVAILABLE,
        requestsDangerousMode = plugin.requestsInProcessExecution,
    )
}
