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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.ui.extensions.extensionStatusPhrase
import com.music.spotui.ui.extensions.formatExtensionSize
import com.music.spotui.ui.extensions.groupSettingsIntoCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionsUiTest {

    @Test
    fun `formatExtensionSize formats megabytes and kilobytes`() {
        assertEquals("4.0 MB", formatExtensionSize(4L * 1024L * 1024L))
        assertEquals("0.5 MB", formatExtensionSize(512L * 1024L))
        assertEquals("64 KB", formatExtensionSize(64L * 1024L))
        assertEquals(null, formatExtensionSize(null))
    }

    @Test
    fun `extensionStatusPhrase prioritizes broken updating off and sign in`() {
        val base = ExtensionListing(
            id = "yt",
            name = "YouTube",
            tagline = "Tag",
            description = "Desc",
            author = "Author",
            iconUrl = null,
            brandColor = null,
            version = "1.0.0",
            latestVersion = null,
            sizeBytes = null,
            features = setOf(ExtensionFeature.Play),
            sites = listOf("youtube.com"),
            kind = ExtensionKind.Sandboxed,
            phase = ExtensionPhase.Installed,
            enabled = true,
            account = ExtensionAccount.SignedOut,
            statusText = null,
            hasSettings = false,
        )
        assertEquals("Sign in needed", extensionStatusPhrase(base))
        assertEquals("Off", extensionStatusPhrase(base.copy(enabled = false)))
        assertEquals("Updating", extensionStatusPhrase(base.copy(phase = ExtensionPhase.Updating(0.5f))))
        assertEquals("Couldn't start", extensionStatusPhrase(base.copy(phase = ExtensionPhase.Broken("Couldn't start"))))
        assertEquals(
            "Disabled: this extension was revoked",
            extensionStatusPhrase(base.copy(enabled = false, phase = ExtensionPhase.Broken("Disabled: this extension was revoked"))),
        )
        assertEquals(ExtensionPublisherKind.Official, base.publisherKind)
        assertEquals("Obelisk Bots", base.publisherName)
    }

    @Test
    fun `extensionEvents records last SignInNeeded`() {
        ExtensionEvents.clearLastSignInNeeded()
        val event = ExtensionEvent.SignInNeeded("youtube", "YouTube", "track-1")
        ExtensionEvents.emit(event)
        assertEquals(event, ExtensionEvents.lastSignInNeeded.value)
        ExtensionEvents.clearLastSignInNeeded()
        assertTrue(ExtensionEvents.lastSignInNeeded.value == null)
    }

    @Test
    fun `groupSettingsIntoCards splits GROUP headings into separate cards cleanly`() {
        val items = listOf(
            SettingItem(key = "intro", type = PluginContract.SettingType.TOGGLE, title = "Enable"),
            SettingItem(key = "grp_cache", type = PluginContract.SettingType.GROUP, title = "Cache maintenance"),
            SettingItem(
                key = "clear_intro",
                type = PluginContract.SettingType.ACTION,
                title = "Clear intro cache",
                summary = "Removes cached 4 s FLAC intros (0.0 MB on disk) so rows re-warm cleanly.",
            ),
            SettingItem(
                key = "clear_match",
                type = PluginContract.SettingType.ACTION,
                title = "Clear match & lyrics cache",
                summary = "Drops saved track matches and cached lyrics.",
            ),
        )
        val sections = groupSettingsIntoCards(items, defaultHeading = "Settings")
        assertEquals(2, sections.size)
        assertEquals("Settings", sections[0].heading)
        assertEquals(listOf("intro"), sections[0].items.map { it.key })
        assertEquals("Cache maintenance", sections[1].heading)
        assertEquals(listOf("clear_intro", "clear_match"), sections[1].items.map { it.key })
    }
}
