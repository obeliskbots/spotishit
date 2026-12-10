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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that Dangerous Mode requires the typed plugin name and is tied to approval. */
class DangerousModeStateHolderTest {

    private val plugin = testPlugin(
        id = "plugin.danger",
        capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
        dangerous = true,
        displayName = "Danger Plugin",
    )
    private val catalog = testCatalog(plugin)
    private val trust = testTrust()
    private val dangerous = FakeDangerousModeControl(trust)
    private val holder = DangerousModeStateHolder(catalog, trust, dangerous)

    private fun approveSandboxed() {
        trust.approvePlugin(
            packageName = plugin.packageName,
            signingCertSha256 = plugin.signingCertSha256,
            approvedCapabilities = plugin.capabilities and
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS.inv(),
            enabled = true,
        )
    }

    @Test
    fun dangerousModeRequiresExplicitTypedConfirmation() {
        approveSandboxed()
        holder.load(plugin.pluginId)

        assertFalse(holder.state.value.canConfirm)
        assertEquals(DangerousModeConfirmationResult.CONFIRMATION_REQUIRED, holder.confirm())
        assertFalse(trust.isDangerousModeApproved(plugin))

        holder.updateConfirmation("Danger")
        assertFalse(holder.state.value.canConfirm)
        assertEquals(DangerousModeConfirmationResult.CONFIRMATION_REQUIRED, holder.confirm())
        assertFalse(trust.isDangerousModeApproved(plugin))

        holder.updateConfirmation("  Danger Plugin  ")
        assertTrue(holder.state.value.canConfirm)
        assertEquals(DangerousModeConfirmationResult.GRANTED, holder.confirm())
        assertTrue(trust.isDangerousModeApproved(plugin))
        assertTrue(holder.state.value.approved)
    }

    @Test
    fun dangerousModeRequiresSandboxedApprovalFirst() {
        holder.load(plugin.pluginId)
        holder.updateConfirmation(plugin.displayName)

        assertEquals(DangerousModeConfirmationResult.PLUGIN_NOT_APPROVED, holder.confirm())
        assertFalse(trust.isDangerousModeApproved(plugin))
    }

    @Test
    fun turningOffFlagsRestartAndClearsConsent() {
        approveSandboxed()
        trust.grantDangerousMode(plugin.packageName, plugin.signingCertSha256)
        holder.load(plugin.pluginId)
        assertTrue(holder.state.value.approved)

        assertTrue(holder.disableForPlugin())
        assertFalse(trust.isDangerousModeApproved(plugin))
        assertTrue(holder.state.value.restartRequired)
    }
}
