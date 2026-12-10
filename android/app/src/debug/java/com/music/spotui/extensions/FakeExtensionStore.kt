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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory [ExtensionStore] covering every [ExtensionPhase] and [ExtensionAccount] state
 * for Compose previews and debug screenshot verification.
 */
class FakeExtensionStore(
    initialState: ExtensionsState = defaultState(),
) : ExtensionStore {

    private val _state = MutableStateFlow(initialState)
    override val state: StateFlow<ExtensionsState> = _state.asStateFlow()

    var lastSignInId: String? = null
        private set

    override suspend fun refreshCatalog(force: Boolean) {
        if (_state.value.catalogStatus is CatalogStatus.Offline) {
            _state.value = _state.value.copy(catalogStatus = CatalogStatus.Idle)
        }
    }

    override suspend fun install(id: String) {
        val entry = _state.value.discover.firstOrNull { it.id == id } ?: return
        val updated = entry.copy(
            phase = ExtensionPhase.Installed,
            enabled = true,
            statusText = "Ready",
        )
        _state.value = _state.value.copy(
            installed = _state.value.installed + updated,
            discover = _state.value.discover.filterNot { it.id == id },
        )
    }

    override suspend fun update(id: String) {
        _state.value = _state.value.copy(
            installed = _state.value.installed.map { item ->
                if (item.id == id) {
                    item.copy(
                        version = item.latestVersion ?: item.version,
                        latestVersion = null,
                        phase = ExtensionPhase.Installed,
                        statusText = "Ready",
                    )
                } else {
                    item
                }
            },
        )
    }

    override suspend fun uninstall(id: String) {
        val entry = _state.value.installed.firstOrNull { it.id == id } ?: return
        val catalogEntry = entry.copy(
            phase = ExtensionPhase.NotInstalled(available = true),
            enabled = false,
            statusText = null,
        )
        _state.value = _state.value.copy(
            installed = _state.value.installed.filterNot { it.id == id },
            discover = listOf(catalogEntry) + _state.value.discover,
        )
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        _state.value = _state.value.copy(
            installed = _state.value.installed.map { item ->
                if (item.id == id) item.copy(enabled = enabled, statusText = if (enabled) "Ready" else "Off") else item
            },
            advanced = _state.value.advanced.map { item ->
                if (item.id == id) item.copy(enabled = enabled, statusText = if (enabled) "Ready" else "Off") else item
            },
        )
    }

    override suspend fun setAutoUpdate(enabled: Boolean) {
        _state.value = _state.value.copy(autoUpdate = enabled)
    }

    override fun startSignIn(id: String): Boolean {
        lastSignInId = id
        _state.value = _state.value.copy(
            installed = _state.value.installed.map { item ->
                if (item.id == id) {
                    item.copy(
                        account = ExtensionAccount.SignedIn("listener@example.com"),
                        statusText = "Ready",
                    )
                } else {
                    item
                }
            },
        )
        return true
    }

    override suspend fun signOut(id: String) {
        _state.value = _state.value.copy(
            installed = _state.value.installed.map { item ->
                if (item.id == id) {
                    item.copy(
                        account = ExtensionAccount.SignedOut,
                        statusText = "Sign in needed",
                    )
                } else {
                    item
                }
            },
        )
    }

    companion object {
        fun emptyState(): ExtensionsState = ExtensionsState(
            installed = emptyList(),
            discover = listOf(
                monochromeCatalog(),
                youtubeCatalog(),
                noteburnerComingSoon(),
            ),
            advanced = emptyList(),
            catalogStatus = CatalogStatus.Idle,
            autoUpdate = true,
        )

        fun defaultState(): ExtensionsState = ExtensionsState(
            installed = listOf(
                ExtensionListing(
                    id = "monochrome",
                    name = "Monochrome",
                    tagline = "Lossless FLAC streaming",
                    description = "Streams lossless and hi-res FLAC audio with synced lyrics.",
                    author = "Spotishit contributors",
                    iconUrl = null,
                    brandColor = 0xFF3B3B46,
                    version = "1.4.0",
                    latestVersion = "1.5.0",
                    sizeBytes = 3_400_000L,
                    features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
                    sites = listOf("tracks.monochrome.st", "lrc.red"),
                    kind = ExtensionKind.Sandboxed,
                    phase = ExtensionPhase.UpdateAvailable("1.5.0"),
                    enabled = true,
                    account = ExtensionAccount.NotNeeded,
                    statusText = "Ready · FLAC 24-bit",
                    hasSettings = true,
                ),
                ExtensionListing(
                    id = "youtube",
                    name = "YouTube",
                    tagline = "Play and save from YouTube",
                    description = "Matches and streams audio from YouTube Music and YouTube.",
                    author = "Spotishit contributors",
                    iconUrl = null,
                    brandColor = 0xFFE62117,
                    version = "2.3.0",
                    latestVersion = null,
                    sizeBytes = 4_200_000L,
                    features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
                    sites = listOf("youtube.com", "googlevideo.com", "ytimg.com"),
                    kind = ExtensionKind.Sandboxed,
                    phase = ExtensionPhase.Installed,
                    enabled = true,
                    account = ExtensionAccount.SignedOut,
                    statusText = "Sign in needed",
                    hasSettings = true,
                ),
            ),
            discover = listOf(
                noteburnerComingSoon(),
                ExtensionListing(
                    id = "example-lyrics",
                    name = "Example lyrics",
                    tagline = "Synced lyrics for more songs",
                    description = "Provides word-by-word synced lyrics from community providers.",
                    author = "Spotishit contributors",
                    iconUrl = null,
                    brandColor = 0xFF7B5CFF,
                    version = "1.0.2",
                    latestVersion = null,
                    sizeBytes = 1_100_000L,
                    features = setOf(ExtensionFeature.Lyrics),
                    sites = listOf("lyrics.example", "cdn.lyrics.example"),
                    kind = ExtensionKind.Sandboxed,
                    phase = ExtensionPhase.Installing(0.62f),
                    enabled = false,
                    account = ExtensionAccount.NotNeeded,
                    statusText = null,
                    hasSettings = false,
                ),
            ),
            advanced = listOf(
                ExtensionListing(
                    id = "dev-apk-sample",
                    name = "Developer APK sample",
                    tagline = "Separate Android plugin package",
                    description = "Local developer APK plugin for testing.",
                    author = "Developer",
                    iconUrl = null,
                    brandColor = null,
                    version = "0.9.0",
                    latestVersion = null,
                    sizeBytes = null,
                    features = setOf(ExtensionFeature.Play),
                    sites = emptyList(),
                    kind = ExtensionKind.Apk,
                    phase = ExtensionPhase.Installed,
                    enabled = false,
                    account = ExtensionAccount.NotNeeded,
                    statusText = "Off",
                    hasSettings = false,
                ),
            ),
            catalogStatus = CatalogStatus.Idle,
            autoUpdate = true,
        )

        fun monochromeCatalog(): ExtensionListing = ExtensionListing(
            id = "monochrome",
            name = "Monochrome",
            tagline = "Lossless FLAC streaming",
            description = "Streams lossless and hi-res FLAC audio with synced lyrics.",
            author = "Spotishit contributors",
            iconUrl = null,
            brandColor = 0xFF3B3B46,
            version = "1.4.0",
            latestVersion = null,
            sizeBytes = 3_400_000L,
            features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
            sites = listOf("tracks.monochrome.st", "lrc.red"),
            kind = ExtensionKind.Sandboxed,
            phase = ExtensionPhase.NotInstalled(available = true),
            enabled = false,
            account = ExtensionAccount.NotNeeded,
            statusText = null,
            hasSettings = true,
        )

        fun youtubeCatalog(): ExtensionListing = ExtensionListing(
            id = "youtube",
            name = "YouTube",
            tagline = "Play and save from YouTube",
            description = "Matches and streams audio from YouTube Music and YouTube.",
            author = "Spotishit contributors",
            iconUrl = null,
            brandColor = 0xFFE62117,
            version = "2.3.0",
            latestVersion = null,
            sizeBytes = 4_200_000L,
            features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
            sites = listOf("youtube.com", "googlevideo.com", "ytimg.com"),
            kind = ExtensionKind.Sandboxed,
            phase = ExtensionPhase.NotInstalled(available = true),
            enabled = false,
            account = ExtensionAccount.SignedOut,
            statusText = null,
            hasSettings = true,
        )

        fun noteburnerComingSoon(): ExtensionListing = ExtensionListing(
            id = "noteburner",
            name = "NoteBurner",
            tagline = "Save songs for offline listening",
            description = "Saves tracks to your music folder for offline playback.",
            author = "Spotishit contributors",
            iconUrl = null,
            brandColor = 0xFFE86A1C,
            version = null,
            latestVersion = null,
            sizeBytes = null,
            features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
            sites = emptyList(),
            kind = ExtensionKind.Sandboxed,
            phase = ExtensionPhase.NotInstalled(available = false),
            enabled = false,
            account = ExtensionAccount.NotNeeded,
            statusText = null,
            hasSettings = false,
        )
    }
}
