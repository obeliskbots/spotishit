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
package com.music.spotui.ui.extensions

import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionCapabilitiesTest {
    private val base = ExtensionListing(
        id = "flac",
        name = "Lossless FLAC",
        tagline = "Tag",
        description = "Desc",
        author = "Someone",
        iconUrl = null,
        brandColor = null,
        version = "1.0.0",
        latestVersion = null,
        sizeBytes = null,
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("www.qobuz.com", "api.zarz.moe", "tidal.com"),
        kind = ExtensionKind.Sandboxed,
        phase = ExtensionPhase.Installed,
        enabled = true,
        account = ExtensionAccount.NotNeeded,
        statusText = null,
        hasSettings = false,
    )

    private fun titles(listing: ExtensionListing, tone: CapabilityTone) =
        extensionCapabilities(listing).filter { it.tone == tone }.map { it.title }

    @Test
    fun aSandboxedSourceListsOnlySafeLines() {
        val lines = extensionCapabilities(base.copy(lossless = true))
        assertTrue(lines.all { it.tone == CapabilityTone.SAFE })
        assertEquals(
            listOf(
                "Plays songs when Spotify can't",
                "Lossless audio",
                "Saves songs to your music folder",
                "Runs sandboxed",
                "Contacts 3 websites",
            ),
            lines.map { it.title },
        )
    }

    @Test
    fun accountsKeysDevicesAndUnreviewedCodeAreYellowAndComeLast() {
        val listing = base.copy(
            features = setOf(ExtensionFeature.Play, ExtensionFeature.Devices),
            kind = ExtensionKind.Dangerous,
            hostAccounts = listOf("spotify"),
            account = ExtensionAccount.SignedOut,
            setup = ExtensionSetup(kind = ExtensionSetup.Kind.API_KEY, summary = "Key"),
            publisherKind = ExtensionPublisherKind.Unverified,
        )
        assertEquals(
            listOf(
                "Runs inside Spotishit",
                "Connects to other devices",
                "Uses your Spotify session",
                "Signs in to its service",
                "Uses your API key",
                "Not reviewed",
            ),
            titles(listing, CapabilityTone.CAUTION),
        )
        assertEquals(CapabilityTone.CAUTION, extensionCapabilities(listing).last().tone)
    }

    @Test
    fun anExtensionWithoutSitesSaysItHasNoInternet() {
        assertTrue("No internet access" in titles(base.copy(sites = emptyList()), CapabilityTone.SAFE))
    }

    @Test
    fun privacySitesGroupsNamesBySite() {
        val privacy = privacySites(
            listOf(
                "https://www.qobuz.com/", "api.zarz.moe", "song.link", "api.deezer.com", "deezer.com",
                "*.deezer.com", "music.163.com", "*.music.163.com", "api.tidal.com", "tidal.com",
            ),
        )
        assertEquals(false, privacy.anyHost)
        assertEquals(
            listOf(
                PrivacySite("163.com", "music.163.com and its subdomains"),
                PrivacySite("deezer.com", "and all its subdomains"),
                PrivacySite("qobuz.com", null),
                PrivacySite("song.link", null),
                PrivacySite("tidal.com", "api.tidal.com"),
                PrivacySite("api.zarz.moe", null),
            ),
            privacy.sites,
        )
    }

    @Test
    fun aBareStarAllowsAnyWebsiteAndIsYellow() {
        val listing = base.copy(sites = listOf("*", "api.zarz.moe"))
        assertTrue(privacySites(listing.sites).anyHost)
        assertTrue("Can contact any website" in titles(listing, CapabilityTone.CAUTION))
        assertTrue(titles(listing, CapabilityTone.SAFE).none { it.startsWith("Contacts") })
    }
}
