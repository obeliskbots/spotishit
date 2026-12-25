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
import java.io.File

/**
 * The contract between the Extensions screens and the extension runtime.
 *
 * The screens read [state] and call the actions below; they never talk to the plugin host,
 * the package manager or the network directly. The runtime implementation
 * (`BundleExtensionStore`) merges three sources into one list: the extension catalog
 * (discoverable, not installed), sandboxed bundles installed inside the app, and APK or
 * Dangerous Mode plugins found by the plugin host (shown under Advanced).
 */
interface ExtensionStore {

    /** Current catalog, installed extensions and pending operations. */
    val state: StateFlow<ExtensionsState>

    /** Current external install sheet state (for `.sxt` files or `spotishit://extension/<id>`). */
    val externalInstallState: StateFlow<ExternalInstallState?>
        get() = MutableStateFlow(null)

    /** Fetches the catalog again using a 10-minute stale-while-revalidate window unless forced. */
    suspend fun refreshCatalog(force: Boolean = false)

    /**
     * Downloads, verifies and installs a catalog entry. Progress is reported through [state].
     * Returns whether it was installed; the store shows the reason when it was not.
     */
    suspend fun install(id: String): Boolean

    /** Installs the newer catalog version of an installed bundle, keeping its settings and sign-in. */
    suspend fun update(id: String)

    /** Removes an installed bundle with its settings, cache and stored sign-in. */
    suspend fun uninstall(id: String)

    /** Turns an installed extension on or off without removing it. */
    suspend fun setEnabled(id: String, enabled: Boolean)

    /** Turns automatic updates for sandboxed bundles on or off (on by default). */
    suspend fun setAutoUpdate(enabled: Boolean)

    /** Turns Developer mode (allowing unregistered-key `.sxt` installs) on or off. */
    suspend fun setDeveloperMode(enabled: Boolean) {}

    /** Allows extensions declaring `hostAccounts` read-only access to active host sessions. */
    suspend fun setAllowHostAccounts(enabled: Boolean) {}

    /** Prepares the external install sheet for a `spotishit://extension/<id>` deep link. */
    suspend fun openExternalExtensionLink(id: String) {}

    /** Prepares the external install sheet for a local `.sxt` file (copied from file/content/share URI). */
    suspend fun openExternalBundleFile(
        file: File,
        displayName: String? = null,
        deleteFileOnDismiss: Boolean = false,
    ) {}

    /** Reports a plain failure message on the external install sheet when reading the URI failed. */
    fun reportExternalInstallFailure(name: String?, reason: String) {}

    /** Confirms installation of the bundle currently presented on [externalInstallState]. */
    suspend fun confirmExternalInstall() {}

    /** Dismisses the external install sheet and cleans up any staged temporary files. */
    fun dismissExternalInstall() {}

    /**
     * Starts the extension's own sign-in flow. Returns `false` when the extension has none,
     * in which case the screen opens the extension's detail page instead.
     */
    fun startSignIn(id: String): Boolean

    /** Signs out of the extension's account, if it has one. */
    suspend fun signOut(id: String)
}

/** Everything the Extensions screens draw. */
data class ExtensionsState(
    val installed: List<ExtensionListing> = emptyList(),
    val discover: List<ExtensionListing> = emptyList(),
    /** APK and Dangerous Mode plugins found on the device. Shown only under Advanced. */
    val advanced: List<ExtensionListing> = emptyList(),
    val catalogStatus: CatalogStatus = CatalogStatus.Idle,
    val autoUpdate: Boolean = true,
    val developerMode: Boolean = false,
    val allowHostAccounts: Boolean = false,
)

/** State of the last catalog fetch. */
sealed interface CatalogStatus {
    data object Idle : CatalogStatus
    data object Loading : CatalogStatus
    /** The catalog could not be fetched; installed extensions keep working. */
    data class Offline(val message: String) : CatalogStatus
}

/** Verification / trust tier of an extension's publisher. */
enum class ExtensionPublisherKind {
    /** Signed by Obelisk Bots's official key. */
    Official,
    /** Signed by a community developer key listed in the signed catalog. */
    Community,
    /** Installed in Developer mode from an unregistered signing key. */
    Unverified,
}

/** Preview details shown in the external `.sxt` / `spotishit://extension/<id>` install sheet. */
data class ExternalInstallPreview(
    val id: String,
    val name: String,
    val tagline: String,
    val description: String,
    val iconUrl: String?,
    val brandColor: Long?,
    val version: String,
    val installedVersion: String?,
    val sizeBytes: Long?,
    val features: Set<ExtensionFeature>,
    val sites: List<String>,
    val publisherName: String,
    val publisherKind: ExtensionPublisherKind,
    val hostAccounts: List<String> = emptyList(),
    val origin: String? = null,
)

/** Lifecycle of an external `.sxt` or `spotishit://extension/<id>` install sheet. */
sealed interface ExternalInstallState {
    data object Loading : ExternalInstallState
    data class Ready(val preview: ExternalInstallPreview) : ExternalInstallState
    data class Installing(val preview: ExternalInstallPreview, val progress: Float?) : ExternalInstallState
    data class Installed(val preview: ExternalInstallPreview) : ExternalInstallState
    data class Refused(
        val name: String?,
        val reason: String,
        val iconUrl: String? = null,
        val brandColor: Long? = null,
    ) : ExternalInstallState
}

/** One extension as the screens show it, whether installed or only listed in the catalog. */
data class ExtensionListing(
    val id: String,
    val name: String,
    /** One short line, for example "Lossless FLAC streaming". */
    val tagline: String,
    /** Longer plain-language description for the detail page. */
    val description: String,
    val author: String,
    val iconUrl: String?,
    /** Accent used behind the icon on the detail page, ARGB. Null uses the theme accent. */
    val brandColor: Long?,
    val version: String?,
    val latestVersion: String?,
    val sizeBytes: Long?,
    val features: Set<ExtensionFeature>,
    /** Hosts the extension may reach, as declared in its manifest. Empty for APK plugins. */
    val sites: List<String>,
    val kind: ExtensionKind,
    val phase: ExtensionPhase,
    val enabled: Boolean,
    val account: ExtensionAccount,
    /** Short status written by the extension itself, for example "Ready · FLAC 24-bit". */
    val statusText: String?,
    /** Settings the extension declares, rendered by the host with themed controls. */
    val hasSettings: Boolean,
    val publisherName: String = "Obelisk Bots",
    val publisherKind: ExtensionPublisherKind = ExtensionPublisherKind.Official,
    val screenshots: List<String> = emptyList(),
    val updatedAt: String? = null,
    val installs: Long = 0L,
    val hostAccounts: List<String> = emptyList(),
    val origin: String? = null,
    val category: String? = null,
    /**
     * True when the extension returns lossless audio (FLAC, ALAC or WAV): declared by its
     * manifest or catalog entry, or known for the built-in lossless sources. The quality setting
     * and the store's Lossless filter use it.
     */
    val lossless: Boolean = false,
    /**
     * True when the extension's sign-in is a browser check that needs no account. The app runs it
     * when the extension asks for it; the detail page offers to run it again.
     */
    val browserCheck: Boolean = false,
    /**
     * What the listener has to set up outside Spotishit before the extension plays, such as an
     * account or an API key ([ExtensionSetups]); null when nothing is needed.
     */
    val setup: com.music.spotui.plugin.host.bundle.ExtensionSetup? = null,
    /** True for an installed extension whose [setup] is not done yet. */
    val setupNeeded: Boolean = false,
    /**
     * True when the extension's last status, also one from before the app was restarted, says it is
     * not authenticated, for example a browser check that has not passed yet. Used with
     * [setupNeeded] to decide what needs the listener's attention ([ExtensionIssues]).
     */
    val needsAction: Boolean = false,
)

/** What an extension adds, shown as chips and as rows on the detail page. */
enum class ExtensionFeature { Play, Download, Lyrics, Devices, Look, Blocks }

/** How the extension is packaged and run. */
enum class ExtensionKind {
    /** Installed in-app from the catalog and run in an isolated process. */
    Sandboxed,
    /** A separately installed APK plugin (developer path). */
    Apk,
    /** Loaded into the app process after explicit Dangerous Mode consent. */
    Dangerous,
}

/** Lifecycle of an extension as the user sees it. */
sealed interface ExtensionPhase {
    /** Listed in the catalog but not installed. [available] is false for "Coming soon" entries. */
    data class NotInstalled(val available: Boolean) : ExtensionPhase
    /** Download or install running. [progress] is 0..1, or null while indeterminate. */
    data class Installing(val progress: Float?) : ExtensionPhase
    data object Installed : ExtensionPhase
    data class UpdateAvailable(val version: String) : ExtensionPhase
    data class Updating(val progress: Float?) : ExtensionPhase
    /** Installed but failed to start or verify. [message] is plain language. */
    data class Broken(val message: String) : ExtensionPhase
}

/**
 * Account state of an extension.
 *
 * Extensions report sign-in state through `PluginStatus.authenticated` and declare whether
 * they need an account in their manifest. The host, not the extension, decides what the
 * user sees: an extension that needs sign-in and is signed out is skipped during playback and
 * the app shows "Sign in to <name>" instead of an error.
 */
sealed interface ExtensionAccount {
    data object NotNeeded : ExtensionAccount
    data object SignedOut : ExtensionAccount
    data class SignedIn(val displayName: String?) : ExtensionAccount
}
