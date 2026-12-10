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

import com.music.spotui.plugin.api.PluginContract

/**
 * Outcome of checking a plugin's declared API version range against the host's supported range.
 */
sealed class CompatibilityResult {
    abstract val isCompatible: Boolean

    /** Plugin and host API versions overlap. */
    data object Compatible : CompatibilityResult() {
        override val isCompatible: Boolean = true
    }

    /** Plugin requires a newer host or targets an unsupported older contract version. */
    data class Incompatible(val reason: String) : CompatibilityResult() {
        override val isCompatible: Boolean = false
    }
}

/**
 * Evaluates plugin API compatibility according to Section 5 of the plugin architecture:
 * `plugin.minHostApiVersion <= hostApiVersion && plugin.apiVersion >= hostMinSupportedApiVersion`.
 */
class ApiCompatibilityChecker(
    val hostApiVersion: Int = PluginContract.API_VERSION,
    val hostMinSupportedApiVersion: Int = PluginContract.MIN_SUPPORTED_HOST_API_VERSION,
) {
    /** Evaluates compatibility for [pluginApiVersion] and [pluginMinHostApiVersion]. */
    fun check(pluginApiVersion: Int, pluginMinHostApiVersion: Int): CompatibilityResult {
        if (pluginApiVersion < 1) {
            return CompatibilityResult.Incompatible("Invalid plugin API version $pluginApiVersion")
        }
        if (pluginMinHostApiVersion < 1) {
            return CompatibilityResult.Incompatible("Invalid minimum host API version $pluginMinHostApiVersion")
        }
        if (pluginMinHostApiVersion > hostApiVersion) {
            return CompatibilityResult.Incompatible(
                "Plugin requires host API >= $pluginMinHostApiVersion (host is $hostApiVersion)",
            )
        }
        if (pluginApiVersion < hostMinSupportedApiVersion) {
            return CompatibilityResult.Incompatible(
                "Plugin API $pluginApiVersion is older than host minimum $hostMinSupportedApiVersion",
            )
        }
        return CompatibilityResult.Compatible
    }
}
