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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.AttentionDotColor
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary

/** Whether a capability stays inside safe limits or reaches further than playing music. */
internal enum class CapabilityTone {
    /** Stays within what a music source needs; shown green. */
    SAFE,

    /** Reaches an account, a key, other devices or the app itself; shown yellow. */
    CAUTION,
}

/** One line of what an extension does, as shown on its page. */
internal data class ExtensionCapability(
    val tone: CapabilityTone,
    val title: String,
    val detail: String,
    val glyph: StoreGlyph,
)

/**
 * What [listing] does and what it can reach, built from its declared features, how it runs, the
 * accounts and keys it uses and the addresses it may contact. Safe lines come first.
 */
internal fun extensionCapabilities(listing: ExtensionListing): List<ExtensionCapability> {
    val out = ArrayList<ExtensionCapability>()
    val safe = CapabilityTone.SAFE
    val caution = CapabilityTone.CAUTION
    if (ExtensionFeature.Play in listing.features) {
        out += ExtensionCapability(
            safe,
            "Plays songs when Spotify can't",
            "Spotishit asks it for a song when the sources before it in your order have none.",
            StoreGlyph.Play,
        )
    }
    if (listing.lossless) {
        out += ExtensionCapability(
            safe,
            "Lossless audio",
            "Can return FLAC or ALAC files. With Lossless chosen in Playback quality, it is asked first.",
            StoreGlyph.Lossless,
        )
    }
    if (ExtensionFeature.Download in listing.features) {
        out += ExtensionCapability(
            safe,
            "Saves songs to your music folder",
            "Downloads go to Spotishit's music folder. It can't open other files on the phone.",
            StoreGlyph.Download,
        )
    }
    if (ExtensionFeature.Lyrics in listing.features) {
        out += ExtensionCapability(safe, "Shows synced lyrics", "Adds lyrics that follow the song.", StoreGlyph.Lyrics)
    }
    if (ExtensionFeature.Look in listing.features) {
        out += ExtensionCapability(
            safe,
            "Changes how Spotishit looks",
            "Colours, tabs, text size and the Home layout. Turning it off restores your look.",
            StoreGlyph.Look,
        )
    }
    if (ExtensionFeature.Blocks in listing.features) {
        out += ExtensionCapability(safe, "Adds cards and menu actions", "Extra cards, song menu actions and track credits.", StoreGlyph.Spark)
    }
    if (listing.browserCheck) {
        out += ExtensionCapability(
            safe,
            "Runs a short browser check",
            "No account. A check page opens when the service asks for one.",
            StoreGlyph.Check,
        )
    }
    when (listing.kind) {
        ExtensionKind.Sandboxed -> out += ExtensionCapability(
            safe,
            "Runs sandboxed",
            if (listing.hostAccounts.isEmpty()) {
                "It can't see your files, your other apps or your Spotify account."
            } else {
                "It can't see your files or your other apps."
            },
            StoreGlyph.Shield,
        )
        ExtensionKind.Apk -> out += ExtensionCapability(
            caution,
            "Installed as a separate app",
            "It runs outside Spotishit's sandbox with the permissions Android gave that app.",
            StoreGlyph.Shield,
        )
        ExtensionKind.Dangerous -> out += ExtensionCapability(
            caution,
            "Runs inside Spotishit",
            "It has the same access as Spotishit: your library, settings, downloads and network.",
            StoreGlyph.Shield,
        )
    }
    if (listing.kind == ExtensionKind.Sandboxed) {
        val privacy = privacySites(listing.sites)
        val sites = privacy.sites.size
        out += when {
            privacy.anyHost -> ExtensionCapability(
                caution,
                "Can contact any website",
                "Its manifest allows every HTTPS address, not only the sites listed under Privacy.",
                StoreGlyph.Discover,
            )
            sites == 0 -> ExtensionCapability(safe, "No internet access", "It doesn't contact any website.", StoreGlyph.Shield)
            else -> ExtensionCapability(
                safe,
                if (sites == 1) Lang.t("Contacts 1 website") else Lang.format("Contacts {} websites", sites),
                "Only the sites listed under Privacy. Everything else is blocked.",
                StoreGlyph.Discover,
            )
        }
    }
    if (ExtensionFeature.Devices in listing.features) {
        out += ExtensionCapability(
            caution,
            "Connects to other devices",
            "It can find and control speakers and TVs on your network.",
            StoreGlyph.Radio,
        )
    }
    if (listing.hostAccounts.isNotEmpty()) {
        out += ExtensionCapability(
            caution,
            "Uses your Spotify session",
            "Read-only, and only while \"Allow extensions account credentials\" is on.",
            StoreGlyph.Shield,
        )
    }
    val needsAccount = listing.account !is ExtensionAccount.NotNeeded || listing.setup?.kind == ExtensionSetup.Kind.ACCOUNT
    if (needsAccount) {
        out += ExtensionCapability(
            caution,
            "Signs in to its service",
            "It keeps your sign-in for that service on this phone. Removing it deletes the sign-in.",
            StoreGlyph.Shield,
        )
    }
    if (listing.setup?.kind == ExtensionSetup.Kind.API_KEY) {
        val where = listing.sites.firstOrNull()
        out += ExtensionCapability(
            caution,
            "Uses your API key",
            if (where != null) Lang.format("The key you paste is sent with its requests to {}.", where) else Lang.t("The key you paste is sent with its requests."),
            StoreGlyph.Shield,
        )
    }
    when (listing.publisherKind) {
        ExtensionPublisherKind.Official -> Unit
        ExtensionPublisherKind.Community -> out += ExtensionCapability(
            safe,
            "Reviewed by Obelisk Bots",
            "Made by the community and checked before it was listed.",
            StoreGlyph.Check,
        )
        ExtensionPublisherKind.Unverified -> out += ExtensionCapability(
            caution,
            "Not reviewed",
            "From an unverified publisher. Spotishit has not checked what it does.",
            StoreGlyph.Shield,
        )
    }
    return out.sortedBy { it.tone.ordinal }
}

/** Green for safe lines, the attention yellow of the issue dot for the rest. */
internal fun capabilityColor(tone: CapabilityTone): Color = when (tone) {
    CapabilityTone.SAFE -> CapabilitySafeColor
    CapabilityTone.CAUTION -> AttentionDotColor
}

/** The green used for safe capability lines. */
internal val CapabilitySafeColor = Color(0xFF30D158)

/** One capability line: a tinted glyph, the title in the tone's colour and a short detail. */
@Composable
internal fun ExtensionCapabilityRow(capability: ExtensionCapability) {
    val tint = capabilityColor(capability.tone)
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(LookUi.round(10f))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            StoreIcon(capability.glyph, tint, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = Lang.t(capability.title),
                color = ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 19.sp,
            )
            Text(
                text = Lang.t(capability.detail),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** One site an extension may contact: its domain and, when needed, which names under it. */
internal data class PrivacySite(val domain: String, val detail: String?)

/** The sites of an extension's address list, and whether the list allows every address. */
internal data class PrivacySites(val anyHost: Boolean, val sites: List<PrivacySite>)

/**
 * Groups an extension's declared addresses by site so the Privacy section reads as a short list:
 * `deezer.com`, `api.deezer.com` and `*.deezer.com` become one row "deezer.com" with the detail
 * "and all its subdomains". A bare `*` allows every HTTPS address and is reported as [anyHost].
 */
internal fun privacySites(raw: List<String>): PrivacySites {
    val hosts = raw.map {
        it.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/').trimEnd('.')
    }.filter { it.isNotBlank() }.distinct()
    val anyHost = "*" in hosts
    val groups = hosts.filter { it != "*" }.groupBy { siteOf(it.removePrefix("*.")) }
    val sites = groups.map { (domain, names) ->
        val exact = names.filter { !it.startsWith("*.") }.map { it.removePrefix("www.") }.distinct()
        val wild = names.filter { it.startsWith("*.") }.map { it.removePrefix("*.") }.distinct()
        when {
            domain in wild -> PrivacySite(domain, "and all its subdomains")
            wild.isEmpty() && exact.size == 1 -> PrivacySite(exact.single(), null)
            else -> {
                val parts = wild.sorted().map { "$it and its subdomains" } +
                    exact.filter { it != domain && wild.none { w -> it == w || it.endsWith(".$w") } }.sorted()
                PrivacySite(domain, parts.joinToString(", ").ifBlank { null })
            }
        }
    }.sortedWith(compareBy({ siteOf(it.domain) }, { it.domain }))
    return PrivacySites(anyHost, sites)
}

/** The registrable part of [host], such as `deezer.com` for `api.deezer.com`. */
private fun siteOf(host: String): String {
    val labels = host.split('.')
    if (labels.size <= 2) return host
    // Second-level country domains such as co.uk keep three labels.
    val second = labels[labels.size - 2]
    val keep = if (labels.last().length == 2 && second in setOf("co", "com", "org", "net", "ac", "gov", "edu")) 3 else 2
    return labels.takeLast(keep).joinToString(".")
}
