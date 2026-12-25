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

package com.music.spotui.plugin.host.binding

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.debug.ExtensionDebug

/** What the binding manager writes to the extension debug journal. */
internal object CallJournal {

    /** Records an event of a call into [pluginId]. */
    fun call(pluginId: String, level: ExtensionDebug.Level, message: String, durationMs: Long = 0L) =
        ExtensionDebug.record(pluginId, ExtensionDebug.Kind.CALL, level, message, durationMs)

    /** Records an event of [pluginId]'s connection. */
    fun lifecycle(pluginId: String, level: ExtensionDebug.Level, message: String, durationMs: Long = 0L) =
        ExtensionDebug.record(pluginId, ExtensionDebug.Kind.LIFECYCLE, level, message, durationMs)

    /** Records how a call ended for its caller. */
    fun ended(pluginId: String, operationName: String, result: PluginHostResult<*>, elapsedMs: Long) {
        when (result) {
            is PluginHostResult.Success ->
                call(pluginId, ExtensionDebug.Level.INFO, "$operationName ok" + describeValue(result.value), elapsedMs)
            is PluginHostResult.Failure -> call(
                pluginId,
                if (result.error is PluginHostError.PluginReported) ExtensionDebug.Level.WARN else ExtensionDebug.Level.ERROR,
                "$operationName failed: ${describeError(result.error)}",
                elapsedMs,
            )
        }
    }

    /** Short description of a call result for the debug journal, such as a stream's status. */
    private fun describeValue(value: Any?): String = runCatching {
        when (value) {
            null, Unit -> ""
            is StreamResult -> buildString {
                append(" (stream status ").append(value.status)
                append(", transport ").append(
                    when (value.transportType) {
                        PluginContract.TransportType.URL -> "URL"
                        PluginContract.TransportType.PIPE_FD -> "pipe"
                        PluginContract.TransportType.SEEKABLE_FD -> "seekable file"
                        else -> value.transportType.toString()
                    },
                )
                value.streamUrl?.takeIf { it.isNotBlank() }?.let { append(", ").append(ExtensionDebug.describeUrl(it)) }
                value.audio?.let { audio ->
                    append(", ").append(audio.mimeType)
                    if (audio.bitrateKbps > 0) append(' ').append(audio.bitrateKbps).append(" kbps")
                    if (audio.sampleRateHz > 0) append(' ').append(audio.sampleRateHz).append(" Hz")
                }
                if (value.introPrefixBytes > 0) append(", intro ").append(value.introPrefixBytes).append(" bytes")
                if (!value.drmScheme.isNullOrBlank()) append(", protected ").append(value.drmScheme)
                value.error?.let { append(", error ").append(errorName(it.code)).append(' ').append(it.message) }
                append(')')
            }
            is MatchResult -> " (matched=${value.matched}, confidence=${value.confidence})"
            is Collection<*> -> " (${value.size} item(s))"
            is Boolean, is Number -> " ($value)"
            else -> ""
        }
    }.getOrDefault("")

    /** Error text for the debug journal, including the plugin's own error code when it reported one. */
    private fun describeError(error: PluginHostError): String = when (error) {
        is PluginHostError.PluginReported ->
            "${errorName(error.pluginError.code)}: ${error.pluginError.message.ifBlank { "no message" }}"
        else -> "${error.javaClass.simpleName}: ${error.message}" +
            ((error as? PluginHostError.BindingFailed)?.cause?.let { " [${it.javaClass.simpleName}]" } ?: "")
    }

    private fun errorName(code: Int): String = when (code) {
        PluginContract.ErrorCode.ERROR_NONE -> "NONE"
        PluginContract.ErrorCode.ERROR_UNKNOWN -> "UNKNOWN"
        PluginContract.ErrorCode.ERROR_NETWORK -> "NETWORK"
        PluginContract.ErrorCode.ERROR_NOT_FOUND -> "NOT_FOUND"
        PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> "AUTH_REQUIRED"
        PluginContract.ErrorCode.ERROR_RATE_LIMITED -> "RATE_LIMITED"
        PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED -> "ACCOUNT_SUSPENDED"
        PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE -> "QUALITY_UNAVAILABLE"
        PluginContract.ErrorCode.ERROR_INVALID_ARGUMENT -> "INVALID_ARGUMENT"
        PluginContract.ErrorCode.ERROR_UNSUPPORTED -> "UNSUPPORTED"
        PluginContract.ErrorCode.ERROR_CANCELLED -> "CANCELLED"
        PluginContract.ErrorCode.ERROR_HOST_REJECTED -> "HOST_REJECTED"
        else -> "ERROR_$code"
    }
}
