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
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks when an extension is left out because it still needs a sign-in, and what the listener is told. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInCheckTest {

    private fun extension(needsSignIn: Boolean = true, bundle: Boolean = true, page: String? = null) = ProviderCandidate.External(
        DiscoveredPlugin(
            pluginId = "source",
            packageName = "source",
            serviceClassName = "source.Service",
            displayName = "Source",
            versionName = "1",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM,
            signingCertSha256 = "a".repeat(64),
            isSandboxedBundle = bundle,
            signInRequirement = if (needsSignIn) PluginContract.SignIn.REQUIRED else PluginContract.SignIn.NONE,
            signInCapture = page,
        ),
        cachedInfo = null,
        approvedCapabilities = PluginContract.Capability.CAP_MEDIA_STREAM,
    )

    private fun check(status: PluginStatus? = null, stored: Boolean = false) = SignInCheck({ status }, { stored })

    private fun message(check: SignInCheck, extension: ProviderCandidate.External): String? =
        (check.refusal(extension)?.error as PluginHostError.PluginReported?)?.pluginError?.userMessage

    @Test
    fun anExtensionWithoutASignInIsAskedForOne() {
        assertEquals("Sign in to Source to play this song", message(check(), extension()))
        assertEquals("Source needs a quick browser check", message(check(), extension(page = "Turnstile ")))
        assertEquals("Source needs a quick browser check", message(check(), extension(page = "bridge")))
    }

    @Test
    fun anExtensionThatCanBeAskedIsNotRefused() {
        assertNull(check().refusal(extension(needsSignIn = false)))
        assertNull("a sign-in is stored", check(stored = true).refusal(extension()))
        assertNull("an installed app tells it itself once it runs", check().refusal(extension(bundle = false)))
    }

    @Test
    fun theAnswerOfARunningExtensionCountsMoreThanTheStoredSignIn() {
        assertNotNull(check(PluginStatus(ready = true, authenticated = false), stored = true).refusal(extension()))
        assertNull(check(PluginStatus(ready = true, authenticated = true)).refusal(extension()))
    }
}
