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

package com.music.spotui.plugin.host.dispatch

import android.util.Log
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderDefaults

/** Log tag of everything that chooses and asks sources. */
private const val TAG = "PluginDispatcher"

/** Writes [message] to the log. A failure to log does not reach the caller. */
internal inline fun logSources(message: () -> String) {
    runCatching { Log.i(TAG, message()) }
}

/** Like [logSources], as a warning. */
internal inline fun warnAboutSource(message: () -> String) {
    runCatching { Log.w(TAG, message()) }
}

/**
 * True for external plugins and in-process extension providers (such as Orpheon JS extensions)
 * that participate in extension hedging, playback-cache reuse, and lookup budgets ahead of
 * built-in Direct playback.
 */
internal fun isExtensionCandidate(candidate: ProviderCandidate): Boolean =
    candidate is ProviderCandidate.External ||
        (candidate is ProviderCandidate.BuiltIn && candidate.id != ProviderDefaults.DIRECT_ID)

internal fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

/** The answer of [pluginId] that it cannot do what was asked, with an error [code] of the plugin API. */
internal fun reported(pluginId: String, code: Int, message: String, retryAfterMs: Long = 0L): PluginHostError.PluginReported =
    PluginHostError.PluginReported(pluginId, PluginError(code = code, message = message, retryAfterMs = retryAfterMs))

/**
 * Calls [use] with [part], the interface of a bound extension that belongs to [capability], or
 * returns that the capability is denied when the extension does not offer it.
 */
internal inline fun <P : Any, T> withPart(
    pluginId: String,
    capability: Int,
    part: P?,
    use: (P) -> PluginHostResult<T>,
): PluginHostResult<T> =
    if (part == null) PluginHostResult.Failure(PluginHostError.CapabilityDenied(pluginId, capability)) else use(part)
