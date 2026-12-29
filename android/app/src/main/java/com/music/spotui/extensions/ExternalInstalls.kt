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

import android.content.Context
import android.util.Log
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleVerificationResult
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.ExternalBundleDecision
import com.music.spotui.plugin.host.bundle.ExternalBundleVerifier
import com.music.spotui.plugin.host.bundle.ExternalLinkDecision
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The install sheet for an extension that was opened from outside the app: a
 * `spotishit://extension/<id>` link or an `.sxt` file. It checks the extension, shows what it is and
 * who made it, and installs it when the listener confirms.
 */
internal class ExternalInstalls(
    private val context: Context,
    private val hostProvider: () -> PluginHost?,
    private val preferences: ExtensionPreferences,
    private val catalogs: CatalogStore,
    private val installer: ExtensionInstaller,
    private val refreshCatalog: suspend (force: Boolean) -> Unit,
) {
    private val _state = MutableStateFlow<ExternalInstallState?>(null)

    /** What the sheet shows, or null while it is closed. */
    val state: StateFlow<ExternalInstallState?> = _state.asStateFlow()

    /** What a tap on Install does. */
    @Volatile
    private var pending: Pending? = null

    /**
     * Grows each time the sheet closes or opens for something else, so a check that is still running
     * then does not bring the closed sheet back.
     */
    private val turn = AtomicInteger()

    /** The files that are deleted when the sheet closes: a copy of the opened file, and its icon. */
    @Volatile
    private var temporaryFiles: List<File> = emptyList()

    /** Shows the catalog entry [id] that a link names. */
    suspend fun openLink(id: String) {
        reset()
        val cleanId = id.trim()
        if (cleanId.isEmpty()) {
            _state.value = ExternalInstallState.Refused(name = null, reason = "This extension link is invalid.")
            return
        }
        _state.value = ExternalInstallState.Loading
        val mine = turn.get()
        if (catalogs.current?.extensions.orEmpty().none { it.id == cleanId }) {
            refreshCatalog(true)
        }
        if (turn.get() != mine) return
        val catalog = catalogs.current
        val decision = ExternalBundleVerifier.verifyCatalogLink(
            extensionId = cleanId,
            catalog = catalog,
            officialKeys = catalogs.officialKeys(catalog),
        )
        _state.value = when (decision) {
            is ExternalLinkDecision.Refused -> ExternalInstallState.Refused(
                name = decision.name,
                reason = decision.reason,
                iconUrl = decision.catalogEntry?.iconUrl,
                brandColor = decision.catalogEntry?.brandColor,
            )
            is ExternalLinkDecision.Allowed -> {
                pending = Pending.FromCatalog(decision.entry)
                ExternalInstallState.Ready(previewOf(decision))
            }
        }
    }

    /** Shows the bundle in [file], which is deleted with the sheet when [deleteFileOnDismiss] is set. */
    suspend fun openFile(file: File, displayName: String?, deleteFileOnDismiss: Boolean) {
        reset()
        val temporary = mutableListOf<File>()
        if (deleteFileOnDismiss) temporary += file
        temporaryFiles = temporary
        _state.value = ExternalInstallState.Loading
        val mine = turn.get()
        if (catalogs.current == null) {
            refreshCatalog(false)
        }
        val result = withContext(Dispatchers.IO) { runCatching { check(file, displayName, temporary) } }
        if (turn.get() != mine) {
            temporary.forEach { left -> runCatching { left.delete() } }
            return
        }
        val (action, checked) = result.getOrElse { error ->
            temporary.forEach { left -> runCatching { left.delete() } }
            pending = null
            _state.value = ExternalInstallState.Refused(
                name = displayName,
                reason = "Extension file could not be read.",
            )
            return
        }
        temporaryFiles = temporary.toList()
        pending = action
        _state.value = checked
    }

    /** What a tap on Install does with [file], or null, and what the sheet shows for it. */
    private fun check(file: File, displayName: String?, temporary: MutableList<File>): Pair<Pending?, ExternalInstallState> {
        val catalog = catalogs.current
        val decision = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = file,
            displayName = displayName,
            catalog = catalog,
            officialKeys = catalogs.officialKeys(catalog),
            developerMode = preferences.developerMode,
            compatibilityChecker = hostProvider()?.compatibilityChecker ?: ApiCompatibilityChecker(),
        )
        return when (decision) {
            is ExternalBundleDecision.Refused -> null to ExternalInstallState.Refused(
                name = decision.name,
                reason = decision.reason,
                iconUrl = decision.catalogEntry?.iconUrl?.ifBlank { null } ?: iconFile(decision.iconBytes, temporary),
                brandColor = decision.catalogEntry?.brandColor,
            )
            is ExternalBundleDecision.Allowed -> {
                val iconUrl = decision.catalogEntry?.iconUrl?.ifBlank { null }
                    ?: iconFile(decision.inspection.iconBytes, temporary)
                val preview = previewOf(decision, iconUrl)
                Pending.FromFile(file, decision.verified, decision.publisherId, preview) to ExternalInstallState.Ready(preview)
            }
        }
    }

    /** Writes the icon of an opened bundle to a file the sheet can show. Returns its address. */
    private fun iconFile(bytes: ByteArray?, temporary: MutableList<File>): String? {
        if (bytes == null) return null
        val folder = File(context.cacheDir, "external-install").apply { mkdirs() }
        val file = File(folder, "icon-${UUID.randomUUID()}.png")
        return runCatching {
            file.writeBytes(bytes)
            temporary += file
            file.toURI().toString()
        }.getOrNull()
    }

    private fun previewOf(decision: ExternalLinkDecision.Allowed): ExternalInstallPreview {
        val entry = decision.entry
        return ExternalInstallPreview(
            id = entry.id,
            name = entry.name,
            tagline = entry.tagline,
            description = entry.description.ifBlank { entry.tagline },
            iconUrl = entry.iconUrl,
            brandColor = entry.brandColor,
            version = entry.version,
            installedVersion = installedVersion(entry.id),
            sizeBytes = entry.sizeBytes.takeIf { it > 0L },
            features = featuresOf(entry.features),
            sites = entry.sites,
            publisherName = decision.publisherName,
            publisherKind = decision.publisherKind.shown(),
            hostAccounts = entry.hostAccounts,
            origin = entry.origin,
        )
    }

    private fun previewOf(decision: ExternalBundleDecision.Allowed, iconUrl: String?): ExternalInstallPreview {
        val manifest = decision.inspection.manifest
        val entry = decision.catalogEntry
        return ExternalInstallPreview(
            id = manifest.id,
            name = manifest.name,
            tagline = manifest.tagline.ifBlank { entry?.tagline.orEmpty() },
            description = manifest.description.ifBlank { manifest.tagline },
            iconUrl = iconUrl,
            brandColor = entry?.brandColor,
            version = manifest.version,
            installedVersion = installedVersion(manifest.id),
            sizeBytes = decision.inspection.sizeBytes,
            features = featuresOf(manifest.capabilitiesMask()),
            sites = manifest.sites,
            publisherName = decision.publisherName,
            publisherKind = decision.publisherKind.shown(),
            hostAccounts = manifest.hostAccounts,
            origin = entry?.origin ?: manifest.origin,
        )
    }

    private fun installedVersion(id: String): String? =
        hostProvider()?.bundleRepository?.findInstalled(id)?.activeVersion

    /** Shows that the opened file could not be read. */
    fun reportFailure(name: String?, reason: String) {
        reset()
        _state.value = ExternalInstallState.Refused(
            name = name,
            reason = reason.ifBlank { "Extension file could not be read." },
        )
    }

    /** Installs what the sheet shows. */
    suspend fun confirm() {
        if (_state.value is ExternalInstallState.Installing) return
        val action = pending ?: return
        // Claim the pending action so a second tap cannot install it twice.
        pending = null
        val host = hostProvider()
        if (host == null) {
            _state.value = ExternalInstallState.Refused(name = null, reason = "Extension runtime is not ready.")
            return
        }
        when (action) {
            is Pending.FromCatalog -> installFromCatalog(action)
            is Pending.FromFile -> installFromFile(host, action)
        }
    }

    private suspend fun installFromCatalog(action: Pending.FromCatalog) {
        val preview = (_state.value as? ExternalInstallState.Ready ?: return).preview
        _state.value = ExternalInstallState.Installing(preview, null)
        val problem = installer.installOrUpdate(action.entry.id, isUpdate = preview.installedVersion != null)
        if (problem == null) installed(preview) else refused(preview, problem)
    }

    private suspend fun installFromFile(host: PluginHost, action: Pending.FromFile) {
        val preview = action.preview
        if (preview.publisherKind == ExtensionPublisherKind.Unverified && !preferences.developerMode) {
            refused(preview, ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE)
            return
        }
        // An unverified file would take over the logins and data saved for a verified extension.
        val existing = host.bundleRepository.findInstalled(preview.id)
        if (preview.publisherKind == ExtensionPublisherKind.Unverified && existing != null &&
            !existing.signerKeyHex.startsWith("unverified:")
        ) {
            refused(preview, "A verified extension with this ID is installed. Remove it first to install this file.")
            return
        }
        _state.value = ExternalInstallState.Installing(preview, null)
        val isUpdate = preview.installedVersion != null
        val enabled = !isUpdate || installer.wasEnabled(host, preview.id)
        val bundle = withContext(Dispatchers.IO) {
            runCatching {
                host.bundleRepository.installVerified(
                    bundleFile = action.file,
                    verified = action.verified,
                    publisherId = action.publisherId,
                    publisherName = preview.publisherName,
                    publisherKind = preview.publisherKind.recorded,
                )
            }
        }.getOrElse { err ->
            Log.w(TAG, "Couldn't install the opened ${preview.id}: $err")
            refused(preview, "Couldn't install extension.")
            return
        }
        installer.finish(host, bundle, isUpdate, enabled)
        installed(preview)
    }

    private fun installed(preview: ExternalInstallPreview) {
        reset()
        _state.value = ExternalInstallState.Installed(preview)
    }

    private fun refused(preview: ExternalInstallPreview, reason: String) {
        _state.value = ExternalInstallState.Refused(
            name = preview.name,
            reason = reason,
            iconUrl = preview.iconUrl,
            brandColor = preview.brandColor,
        )
    }

    /** Closes the sheet. */
    fun dismiss() {
        reset()
        _state.value = null
    }

    private fun reset() {
        turn.incrementAndGet()
        pending = null
        val files = temporaryFiles
        temporaryFiles = emptyList()
        files.forEach { file -> runCatching { file.delete() } }
    }

    private sealed interface Pending {
        class FromCatalog(val entry: CatalogEntry) : Pending

        class FromFile(
            val file: File,
            val verified: BundleVerificationResult.Valid,
            val publisherId: String?,
            val preview: ExternalInstallPreview,
        ) : Pending
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
    }
}
