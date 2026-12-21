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

import com.music.spotui.plugin.host.bundle.ExtensionSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtensionIssuesTest {
    private val base = ExtensionListing(
        id = "ak1ra",
        name = "Ak1ra",
        tagline = "Tag",
        description = "Desc",
        author = "Obelisk Bots",
        iconUrl = null,
        brandColor = null,
        version = "2.0.0",
        latestVersion = null,
        sizeBytes = null,
        features = setOf(ExtensionFeature.Play),
        sites = emptyList(),
        kind = ExtensionKind.Sandboxed,
        phase = ExtensionPhase.Installed,
        enabled = true,
        account = ExtensionAccount.NotNeeded,
        statusText = "Ready · AAC 256 kbps",
        hasSettings = true,
    )

    private val keySetup = ExtensionSetup(
        kind = ExtensionSetup.Kind.API_KEY,
        summary = "Ak1ra needs a wrapper-lite API key.",
        readyKey = "wrapper_api_key",
    )

    @Test
    fun workingAndUninstalledExtensionsHaveNoIssue() {
        assertNull(ExtensionIssues.of(base))
        assertNull(ExtensionIssues.of(base.copy(phase = ExtensionPhase.NotInstalled(true), setupNeeded = true)))
        assertNull(ExtensionIssues.of(base.copy(phase = ExtensionPhase.Updating(0.3f), needsAction = true)))
    }

    @Test
    fun aSwitchedOffExtensionKeepsItsIssueWithoutTheOffStatus() {
        val issue = ExtensionIssues.of(base.copy(enabled = false, statusText = "Off", setup = keySetup, setupNeeded = true))!!
        assertEquals(ExtensionIssues.Fix.ADD_KEY, issue.fix)
        assertEquals("API key needed", issue.problem)
    }

    @Test
    fun missingKeyAsksForTheKeyWithTheExtensionsOwnStatus() {
        val issue = ExtensionIssues.of(
            base.copy(setup = keySetup, setupNeeded = true, statusText = "Add a wrapper-lite API key in settings"),
        )!!
        assertEquals(ExtensionIssues.Fix.ADD_KEY, issue.fix)
        assertEquals("Add a wrapper-lite API key in settings", issue.problem)
        assertEquals("Add key", ExtensionIssues.actionLabel(issue.fix))
    }

    @Test
    fun rejectedBrowserCheckOffersToRunItAgain() {
        val issue = ExtensionIssues.of(
            base.copy(browserCheck = true, needsAction = true, statusText = "Monochrome did not accept the browser check. Run the check again."),
        )!!
        assertEquals(ExtensionIssues.Fix.RUN_CHECK, issue.fix)
    }

    @Test
    fun signedOutAndBrokenExtensionsHaveTheirOwnFix() {
        assertEquals(
            ExtensionIssues.Fix.SIGN_IN,
            ExtensionIssues.of(base.copy(account = ExtensionAccount.SignedOut, statusText = "Sign in needed"))!!.fix,
        )
        val broken = ExtensionIssues.of(base.copy(phase = ExtensionPhase.Broken("Signature changed")))!!
        assertEquals(ExtensionIssues.Fix.OPEN, broken.fix)
        assertEquals("Signature changed", broken.problem)
    }

    @Test
    fun aBareReadyStatusIsReplacedWithWhatIsMissing() {
        val issue = ExtensionIssues.of(base.copy(setup = keySetup, setupNeeded = true, statusText = "Ready"))!!
        assertEquals("API key needed", issue.problem)
    }

    @Test
    fun updateKeepsOnlyExtensionsWithIssues() {
        ExtensionIssues.update(
            listOf(
                base,
                base.copy(id = "mono", name = "Monochrome", browserCheck = true, needsAction = true),
                base.copy(id = "off", enabled = false, statusText = "Off"),
            ),
        )
        assertEquals(listOf("mono"), ExtensionIssues.issues.value.map { it.id })
        assertEquals(listOf("mono"), ExtensionIssues.dotIssues.value.map { it.id })
        ExtensionIssues.update(emptyList())
        assertEquals(emptyList<ExtensionIssues.Issue>(), ExtensionIssues.issues.value)
    }
}
