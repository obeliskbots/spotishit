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
package com.music.spotui.plugin.host

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError

/**
 * Explicit error hierarchy produced by the plugin host during discovery, trust verification,
 * binding, IPC execution, stream bridging, and dangerous-mode loading.
 */
sealed class PluginHostError {
    abstract val message: String
    abstract val userMessage: String?

    /** Plugin has not been approved by the user for its current signing certificate. */
    data class NotApproved(
        val packageName: String,
        override val message: String = "Plugin $packageName is pending user approval",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Plugin approval was revoked because its APK signing certificate changed. */
    data class CertificateMismatch(
        val packageName: String,
        val expectedSha256: String,
        val actualSha256: String,
        override val message: String = "Signing certificate changed for $packageName",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Plugin is approved but currently disabled by the user or auto-disabled after suspension. */
    data class Disabled(
        val pluginId: String,
        override val message: String = "Plugin $pluginId is disabled",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Plugin API version is incompatible with the host API version. */
    data class IncompatibleApi(
        val pluginId: String,
        val pluginApiVersion: Int,
        val pluginMinHostApiVersion: Int,
        override val message: String =
            "Incompatible API for $pluginId (api=$pluginApiVersion, minHost=$pluginMinHostApiVersion)",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Requested capability was not declared or not approved for the plugin. */
    data class CapabilityDenied(
        val pluginId: String,
        val capabilityFlag: Int,
        override val message: String = "Capability $capabilityFlag not approved for $pluginId",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Binding to the plugin Android service failed or timed out. */
    data class BindingFailed(
        val pluginId: String,
        override val message: String,
        val cause: Throwable? = null,
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Plugin Binder died during an operation or before completion. */
    data class RemoteDead(
        val pluginId: String,
        override val message: String = "Remote plugin process died for $pluginId",
        val cause: Throwable? = null,
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Synchronous Binder IPC exceeded its documented host timeout budget. */
    data class Timeout(
        val pluginId: String,
        val operation: String,
        val timeoutMs: Long,
        override val message: String = "$operation timed out after ${timeoutMs}ms for $pluginId",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Host attempted a Binder IPC call on the Android main thread. */
    data class MainThreadForbidden(
        val operation: String,
        override val message: String = "Binder operation '$operation' cannot execute on the main thread",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Operation was cancelled by the caller or preempted by a newer request epoch. */
    data class Cancelled(
        val operation: String,
        override val message: String = "Operation '$operation' cancelled",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Structured error returned by the plugin itself via [PluginError]. */
    data class PluginReported(
        val pluginId: String,
        val pluginError: PluginError,
    ) : PluginHostError() {
        override val message: String = pluginError.message.ifBlank {
            "Plugin $pluginId returned error code ${pluginError.code}"
        }
        override val userMessage: String? = pluginError.userMessage
    }

    /** Pinned track could not be matched or streamed by its pinned provider; fallback is suppressed. */
    data class PinnedUnavailable(
        val pluginId: String,
        val pluginDisplayName: String,
        override val userMessage: String,
        val causeError: PluginHostError? = null,
    ) : PluginHostError() {
        override val message: String = "Pinned provider $pluginId unavailable: $userMessage"
    }

    /** No enabled provider could satisfy the request across the fallback chain. */
    data class AllProvidersFailed(
        val capability: String,
        val attempts: List<ProviderAttemptError>,
        override val message: String = "All providers failed for $capability (${attempts.size} attempt(s))",
    ) : PluginHostError() {
        override val userMessage: String? = attempts.firstNotNullOfOrNull { it.error.userMessage }
    }

    /** Stream result payload could not be adapted for Media3 playback. */
    data class InvalidStreamResult(
        val pluginId: String,
        override val message: String,
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Dangerous mode was not explicitly consented for this plugin's signing certificate. */
    data class DangerousModeNotApproved(
        val packageName: String,
        override val message: String = "Dangerous mode is not approved for $packageName",
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** In-process dangerous plugin loading or instantiation failed. */
    data class DangerousLoadFailed(
        val packageName: String,
        override val message: String,
        val cause: Throwable? = null,
    ) : PluginHostError() {
        override val userMessage: String? = null
    }

    /** Converts this host error to a wire [PluginError] suitable for propagation. */
    fun toPluginError(): PluginError = when (this) {
        is PluginReported -> pluginError
        is NotApproved, is CertificateMismatch, is CapabilityDenied, is DangerousModeNotApproved ->
            PluginError(code = PluginContract.ErrorCode.ERROR_HOST_REJECTED, message = message, userMessage = userMessage)
        is Timeout, is RemoteDead, is BindingFailed ->
            PluginError(code = PluginContract.ErrorCode.ERROR_NETWORK, message = message, retryable = true, userMessage = userMessage)
        is Cancelled ->
            PluginError(code = PluginContract.ErrorCode.ERROR_CANCELLED, message = message, userMessage = userMessage)
        is PinnedUnavailable ->
            PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = message, userMessage = userMessage)
        else ->
            PluginError(code = PluginContract.ErrorCode.ERROR_UNKNOWN, message = message, userMessage = userMessage)
    }
}

/**
 * Records a single failed provider attempt during fallback dispatch.
 */
data class ProviderAttemptError(
    val providerId: String,
    val error: PluginHostError,
)

/**
 * Explicit outcome wrapper returned by host operations.
 */
sealed class PluginHostResult<out T> {
    /** Operation succeeded with [value]. */
    data class Success<T>(val value: T) : PluginHostResult<T>()

    /** Operation failed with [error]. */
    data class Failure(val error: PluginHostError) : PluginHostResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure

    fun getOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): PluginHostError? = (this as? Failure)?.error

    inline fun <R> map(transform: (T) -> R): PluginHostResult<R> = when (this) {
        is Success -> Success(transform(value))
        is Failure -> this
    }
}
