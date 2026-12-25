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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * What follows when a source reports a rate limit, a missing sign-in or a suspended account: the
 * source waits or is switched off, and the listener is told through [events].
 */
internal class FailureEffects(
    private val registry: ProviderRegistry,
    private val trustStore: PluginTrustStore,
    private val bindingManager: PluginBindingManager,
) {
    /** See [PluginDispatcher.rateLimitRedirect]. */
    @Volatile
    var rateLimitRedirect: ((providerId: String, retryAfterMs: Long) -> Long?)? = null

    /** Extensions whose suspended account the listener was told about; also the lock for this set. */
    private val suspendedNotifiedPackages = mutableSetOf<String>()

    private val _events = MutableSharedFlow<DispatcherEvent>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** See [PluginDispatcher.events]. */
    val events: SharedFlow<DispatcherEvent> = _events.asSharedFlow()

    /** Acts on [error] of [candidate]; [trackKey] names the song it was asked for. */
    suspend fun handle(candidate: ProviderCandidate, error: PluginHostError, trackKey: String? = null) {
        val pluginError = (error as? PluginHostError.PluginReported)?.pluginError ?: return
        when (pluginError.code) {
            PluginContract.ErrorCode.ERROR_RATE_LIMITED -> startCooldown(candidate.id, pluginError.retryAfterMs)
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> askForSignIn(candidate, pluginError, trackKey)
            PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED ->
                if (candidate is ProviderCandidate.External) switchOff(candidate, pluginError)
        }
    }

    private fun startCooldown(providerId: String, retryAfterMs: Long) {
        // The application may move the provider to another account and shorten the
        // host-wide wait; without that, the provider waits as long as it asked.
        val override = runCatching { rateLimitRedirect?.invoke(providerId, retryAfterMs) }.getOrNull()
        if (override == null) {
            registry.recordRateLimitCooldown(providerId, retryAfterMs)
        } else if (override > 0L) {
            registry.recordRateLimitCooldown(providerId, override)
        }
    }

    private fun askForSignIn(candidate: ProviderCandidate, error: PluginError, trackKey: String?) {
        val external = candidate as? ProviderCandidate.External
        _events.tryEmit(
            DispatcherEvent.AuthRequired(
                pluginId = candidate.id,
                displayName = candidate.displayName,
                authActivityAction = external?.plugin?.authActivityAction,
                error = error,
            ),
        )
        _events.tryEmit(
            DispatcherEvent.SignInNeeded(
                pluginId = candidate.id,
                displayName = candidate.displayName,
                trackKey = trackKey,
            ),
        )
    }

    private suspend fun switchOff(external: ProviderCandidate.External, error: PluginError) {
        trustStore.setEnabled(external.plugin.packageName, false)
        bindingManager.unbind(external.plugin.pluginId)
        val firstNotification = synchronized(suspendedNotifiedPackages) {
            suspendedNotifiedPackages.add(external.plugin.packageName)
        }
        if (firstNotification) {
            _events.tryEmit(
                DispatcherEvent.AccountSuspended(
                    pluginId = external.id,
                    displayName = external.displayName,
                    error = error,
                ),
            )
        }
    }
}
