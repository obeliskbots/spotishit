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
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderCandidate

/** Tells whether an extension that needs an account can be asked, without starting it. */
internal class SignInCheck(
    private val statusProvider: (String) -> PluginStatus?,
    private val hasStoredAuthProvider: ((String) -> Boolean)?,
) {
    /** The answer for the listener when [candidate] requires a sign-in and has none, or null when it can be asked. */
    fun refusal(candidate: ProviderCandidate.External): PluginHostResult.Failure? {
        if (candidate.plugin.signInRequirement != PluginContract.SignIn.REQUIRED) return null
        val status = statusProvider(candidate.id)
        val signedOut = when {
            status != null -> !status.authenticated
            candidate.plugin.isSandboxedBundle -> hasStoredAuthProvider?.invoke(candidate.id) == false
            else -> false
        }
        if (!signedOut) return null
        // A sign-in page that only hosts a verification widget is a browser check, not an account.
        val capture = candidate.plugin.signInCapture?.trim()
        val browserCheck = capture.equals("turnstile", ignoreCase = true) ||
            capture.equals("bridge", ignoreCase = true)
        return PluginHostResult.Failure(
            PluginHostError.PluginReported(
                candidate.id,
                PluginError(
                    code = PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
                    message = if (browserCheck) {
                        "${candidate.displayName} is waiting for its browser check"
                    } else {
                        "${candidate.displayName} requires sign-in"
                    },
                    userMessage = if (browserCheck) {
                        "${candidate.displayName} needs a quick browser check"
                    } else {
                        "Sign in to ${candidate.displayName} to play this song"
                    },
                ),
            ),
        )
    }
}
