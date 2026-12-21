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

import android.content.ComponentName
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.bundle.ExtensionSetup

/**
 * Static descriptor for an installed Spotishit plugin discovered via `PackageManager`
 * before any service binding occurs.
 */
data class DiscoveredPlugin(
    val pluginId: String,
    val packageName: String,
    val serviceClassName: String,
    val displayName: String,
    val description: String = "",
    val author: String = "",
    val versionName: String = "",
    val versionCode: Long = 0L,
    val apiVersion: Int = 0,
    val minHostApiVersion: Int = 1,
    val capabilities: Int = 0,
    val dangerousModeRequested: Boolean = false,
    val dangerousEntryClass: String? = null,
    val dangerousReason: String? = null,
    val settingsActivityAction: String? = null,
    val authActivityAction: String? = null,
    val signingCertSha256: String = "",
    val signingCertDigests: Set<String> = emptySet(),
    val compatibility: CompatibilityResult = CompatibilityResult.Compatible,
    val validationErrors: List<String> = emptyList(),
    val defaultPriority: Int = 100,
    val supportsWifi: Boolean = true,
    val supportsCellular: Boolean = true,
    val supportedQualities: List<String> = emptyList(),
    val pickerActivityAction: String? = null,
    val uid: Int? = null,
    val isSandboxedBundle: Boolean = false,
    val bundleDirPath: String? = null,
    val bundleEntryClass: String? = null,
    val allowedSites: List<String> = emptyList(),
    val hostAccounts: List<String> = emptyList(),
    val signInRequirement: String = PluginContract.SignIn.NONE,
    val signInUrl: String? = null,
    val signInDoneUrlPrefix: String? = null,
    /** True when the extension writes its sign-in start address to `spotishit.auth.start_url` at runtime. */
    val signInRuntimeUrl: Boolean = false,
    /** How the sign-in window hands the page's result to the extension (manifest `signInCapture`). */
    val signInCapture: String? = null,
    /** One line the sign-in window shows above the page (manifest `signInHint`). */
    val signInHint: String? = null,
    /** API 1.6: the bundle may reach servers the listener adds (manifest `listenerSites`). */
    val listenerSites: Boolean = false,
    /** Whether the bundle declared that it returns lossless audio (manifest `lossless`); null when not declared. */
    val declaresLossless: Boolean? = null,
    /** What the listener has to do before the bundle serves audio (manifest `setup`); null when nothing. */
    val setup: ExtensionSetup? = null,
) {
    /** Android service [ComponentName] used for explicit binding. */
    val componentName: ComponentName
        get() = ComponentName(packageName, serviceClassName)

    /** `true` when manifest metadata, signing certificate, and API versions are all valid. */
    val isValid: Boolean
        get() = validationErrors.isEmpty() &&
            compatibility.isCompatible &&
            signingCertSha256.isNotEmpty()

    /** Returns `true` if the plugin declared [capabilityFlag] in its manifest. */
    fun hasCapability(capabilityFlag: Int): Boolean = (capabilities and capabilityFlag) != 0

    /** Returns `true` if either `DANGEROUS_MODE=true` or `CAP_DANGEROUS_IN_PROCESS` was declared. */
    val requestsInProcessExecution: Boolean
        get() = dangerousModeRequested || hasCapability(PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS)
}
