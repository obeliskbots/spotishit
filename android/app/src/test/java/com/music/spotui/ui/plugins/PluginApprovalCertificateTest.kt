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

import com.music.spotui.plugin.host.trust.PluginApprovalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that an approval belongs to one signing certificate. */
class PluginApprovalCertificateTest {

    private val original = testPlugin(id = "plugin.signed", cert = "aa11")
    private val catalog = testCatalog(original)
    private val trust = testTrust()
    private val approval = PluginApprovalStateHolder(catalog, trust)

    @Test
    fun approvingEnablesTheExtension() {
        assertFalse(trust.isPluginEnabled(original))
        assertFalse(approval.load(original.pluginId)!!.alreadyApproved)

        assertTrue(approval.approve(original.pluginId))

        assertTrue(trust.isPluginEnabled(original))
        assertTrue(approval.load(original.pluginId)!!.alreadyApproved)
    }

    @Test
    fun anUpdateWithAnotherSignerHasToBeApprovedAgain() {
        approval.approve(original.pluginId)
        val updated = original.copy(signingCertSha256 = "bb22", versionName = "2.0")
        trust.reconcileWithDiscovered(listOf(updated))

        assertEquals(PluginApprovalState.REVOKED_CERT_CHANGED, trust.approvalStateFor(updated))
        assertFalse(trust.isPluginEnabled(updated))
        assertFalse(PluginApprovalStateHolder(testCatalog(updated), trust).load(updated.pluginId)!!.alreadyApproved)
    }
}
