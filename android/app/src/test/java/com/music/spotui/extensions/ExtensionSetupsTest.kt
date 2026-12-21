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
package com.music.spotui.extensions

import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugin.host.registry.ProviderDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unit tests for [ExtensionSetups]: which declaration applies and when a setup counts as done. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtensionSetupsTest {

    @Test
    fun ak1raAndArcodHaveKnownSetups() {
        val ak1ra = assertNotNullSetup(ExtensionSetups.known(ProviderDefaults.AK1RA_ID))
        assertEquals(ExtensionSetup.Kind.API_KEY, ak1ra.kind)
        assertEquals("https://t.me/wm_auth_bot", ak1ra.url)
        assertTrue(ak1ra.steps.any { "/newkey" in it })
        assertEquals(ExtensionSetup.Kind.ACCOUNT, assertNotNullSetup(ExtensionSetups.known(ProviderDefaults.ARCOD_ID)).kind)
    }

    @Test
    fun theExtensionsOwnDeclarationWins() {
        val own = ExtensionSetup(ExtensionSetup.Kind.OTHER, "Own")
        val catalog = ExtensionSetup(ExtensionSetup.Kind.ACCOUNT, "Catalog")
        assertSame(own, ExtensionSetups.resolve(ProviderDefaults.AK1RA_ID, own, catalog))
        assertSame(catalog, ExtensionSetups.resolve(ProviderDefaults.AK1RA_ID, null, catalog))
        assertEquals(ExtensionSetup.Kind.API_KEY, ExtensionSetups.resolve(ProviderDefaults.AK1RA_ID, null)?.kind)
    }

    @Test
    fun statusDecidesThenStoredKeyThenAccount() {
        val setup = ExtensionSetups.known(ProviderDefaults.AK1RA_ID)!!
        val none: (String) -> String? = { null }
        val saved: (String) -> String? = { if (it == "wrapper_api_key") "key" else null }

        assertFalse(ExtensionSetups.isDone(setup, status(false), ExtensionAccount.NotNeeded, saved))
        assertTrue(ExtensionSetups.isDone(setup, status(true), ExtensionAccount.NotNeeded, none))
        assertTrue(ExtensionSetups.isDone(setup, null, ExtensionAccount.NotNeeded, saved))
        assertFalse(ExtensionSetups.isDone(setup, null, ExtensionAccount.NotNeeded, none))
        assertTrue(ExtensionSetups.isDone(setup, null, ExtensionAccount.SignedIn(null), none))
    }

    private fun status(authenticated: Boolean) = PluginStatus(ready = true, authenticated = authenticated)

    private fun assertNotNullSetup(setup: ExtensionSetup?): ExtensionSetup {
        assertNotNull(setup)
        return setup!!
    }
}
