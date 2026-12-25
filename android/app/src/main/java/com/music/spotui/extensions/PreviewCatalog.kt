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

import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.registry.ProviderDefaults

/**
 * Offline fallback catalog shown only when no catalog index has been fetched or cached.
 * Preserves the brand colours, sizes, and IDs expected by the Discover screen.
 */
internal val PREVIEW_CATALOG: List<ExtensionListing> = listOf(
    previewEntry(
        id = "com.music.spotui.plugin.monochrome",
        name = "Monochrome",
        tagline = "Lossless and hi-res FLAC streaming",
        brand = 0xFF2BB3A3,
        size = 1_267_295,
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
        sites = listOf("tracks.monochrome.st", "lrc.red", "lyrics-api.binimum.org"),
    ),
    previewEntry(
        id = "com.music.spotui.plugin.youtube",
        name = "YouTube",
        tagline = "Streaming and downloads for any song",
        brand = 0xFFE5322D,
        size = 3_334_689,
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("youtube.com", "googlevideo.com", "ytimg.com"),
    ),
    previewEntry(
        id = "com.music.spotui.plugin.noteburner",
        name = "NoteBurner",
        tagline = "Offline downloads",
        brand = 0xFF6366F1,
        size = null,
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf(
            "spotify.com",
            "scdn.co",
            "spotifycdn.com",
            "akamaized.net",
            "cloudfront.net",
            "fastly.net",
            "noteburner.com",
        ),
        hostAccounts = listOf("spotify"),
    ),
)

private fun previewEntry(
    id: String,
    name: String,
    tagline: String,
    brand: Long,
    size: Long?,
    features: Set<ExtensionFeature>,
    sites: List<String>,
    hostAccounts: List<String> = emptyList(),
) = ExtensionListing(
    id = id,
    name = name,
    tagline = tagline,
    description = tagline,
    author = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
    iconUrl = null,
    brandColor = brand,
    version = null,
    latestVersion = null,
    sizeBytes = size,
    features = features,
    sites = sites,
    kind = ExtensionKind.Sandboxed,
    phase = ExtensionPhase.NotInstalled(available = false),
    enabled = false,
    account = ExtensionAccount.NotNeeded,
    statusText = null,
    hasSettings = false,
    publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
    publisherKind = ExtensionPublisherKind.Official,
    hostAccounts = hostAccounts,
    lossless = ProviderDefaults.returnsLossless(id),
)
