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
package com.music.spotui.plugin.host.trust

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.TestPluginFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginTrustStoreTest {

    @Test
    fun approvalDangerousGrantAndCertificateChangeRevocation() {
        var now = 1_000L
        val storage = InMemoryPluginTrustStorage()
        val store = PluginTrustStore(storage = storage, clock = { now })

        val pluginV1 = TestPluginFixtures.discoveredPlugin(
            pluginId = "org.example.browser",
            packageName = "org.example.browser",
            certSha256 = TestPluginFixtures.CERT_A,
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = "org.example.browser.Entry",
            dangerousReason = "Embedded runtime",
        )

        assertEquals(PluginApprovalState.PENDING_APPROVAL, store.approvalStateFor(pluginV1))
        assertFalse(store.isPluginEnabled(pluginV1))
        assertFalse(store.isDangerousModeApproved(pluginV1))

        // Dangerous grant fails before sandboxed approval.
        assertFalse(store.grantDangerousMode(pluginV1.packageName, TestPluginFixtures.CERT_A))

        // Approve sandboxed plugin -> Dangerous Mode still defaults to OFF.
        store.approvePlugin(pluginV1.packageName, TestPluginFixtures.CERT_A, pluginV1.capabilities)
        assertEquals(PluginApprovalState.APPROVED_ENABLED, store.approvalStateFor(pluginV1))
        assertTrue(store.isPluginEnabled(pluginV1))
        assertFalse(store.isDangerousModeApproved(pluginV1))

        // Grant Dangerous Mode with timestamp.
        now = 2_500L
        assertTrue(store.grantDangerousMode(pluginV1.packageName, TestPluginFixtures.CERT_A))
        assertTrue(store.isDangerousModeApproved(pluginV1))
        assertEquals(2_500L, store.getRecord(pluginV1.packageName)?.dangerousGrantedAtEpochMs)

        // Certificate rotation / mismatch revokes BOTH normal and dangerous approvals.
        val pluginV2DifferentCert = pluginV1.copy(
            signingCertSha256 = TestPluginFixtures.CERT_B,
            signingCertDigests = setOf(TestPluginFixtures.CERT_B),
        )
        val revocations = store.reconcileWithDiscovered(listOf(pluginV2DifferentCert))
        assertEquals(1, revocations.size)
        assertEquals(TestPluginFixtures.CERT_A, revocations.first().previousCertSha256)
        assertEquals(TestPluginFixtures.CERT_B, revocations.first().newCertSha256)

        assertEquals(PluginApprovalState.REVOKED_CERT_CHANGED, store.approvalStateFor(pluginV2DifferentCert))
        assertFalse(store.isPluginEnabled(pluginV2DifferentCert))
        assertFalse(store.isDangerousModeApproved(pluginV2DifferentCert))
        assertNull(store.getRecord(pluginV1.packageName)?.dangerousGrantedAtEpochMs)
    }

    @Test
    fun persistsRecordsAcrossSharedPreferencesInstances() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_trust_prefs_${System.nanoTime()}"
        val store1 = PluginTrustStore(SharedPreferencesTrustStorage(context, prefsName), clock = { 5_000L })

        val plugin = TestPluginFixtures.exampleToneDiscovered()
        store1.approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        store1.setEnabled(plugin.packageName, false)

        val store2 = PluginTrustStore(SharedPreferencesTrustStorage(context, prefsName), clock = { 6_000L })
        val loaded = store2.getRecord(plugin.packageName)
        assertNotNull(loaded)
        assertEquals(PluginApprovalState.APPROVED_DISABLED, store2.approvalStateFor(plugin))
        assertFalse(store2.isPluginEnabled(plugin))

        assertTrue(store2.setEnabled(plugin.packageName, true))
        assertEquals(PluginApprovalState.APPROVED_ENABLED, store2.approvalStateFor(plugin))
    }
}
