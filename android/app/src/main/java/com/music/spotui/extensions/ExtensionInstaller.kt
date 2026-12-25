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
import com.music.spotui.BuildConfig
import com.music.spotui.net.SharedHttp
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.bundle.BundleInstallResult
import com.music.spotui.plugin.host.bundle.BundleInstaller
import com.music.spotui.plugin.host.bundle.BundleVerifier
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.ExternalBundleVerifier
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Installs and updates extensions: bundles of the catalog, the copies the app carries, and script
 * packages.
 *
 * The caller keeps an install running to its end; files are read and written on an I/O thread.
 * [publish] shows the present state, [refreshCatalog] reads the catalog when there is none yet, and
 * [scope] runs what goes on after an install has ended.
 */
internal class ExtensionInstaller(
    private val context: Context,
    private val hostProvider: () -> PluginHost?,
    private val preferences: ExtensionPreferences,
    private val catalogs: CatalogStore,
    private val conditions: ExtensionConditions,
    private val scope: CoroutineScope,
    private val publish: () -> Unit,
    private val refreshCatalog: suspend (force: Boolean) -> Unit,
) {
    private val newSourceOrder = NewSourceOrder(preferences)

    /**
     * Installs [id], or replaces the installed version, which stays when that fails. Returns what the
     * listener is told about a failure, or null once the extension is installed.
     */
    suspend fun installOrUpdate(id: String, isUpdate: Boolean): String? = shown(id, isUpdate) {
        val host = hostProvider() ?: return@shown COULD_NOT_INSTALL
        val catalog = catalogs.current ?: run {
            refreshCatalog(true)
            catalogs.current
        }
        val appCopy = catalogs.preferredAppCopy(id, catalog)
        if (appCopy != null) return@shown installAppCopy(host, appCopy, isUpdate)

        val entry = catalog?.extensions?.firstOrNull { it.id == id }
        if (catalog == null || entry == null) return@shown "Extension was not found in the catalog."
        val refusal = when {
            !entry.isAvailable -> ExternalBundleVerifier.REFUSED_UNAVAILABLE_MESSAGE
            catalog.isBundleRevoked(entry.signerKey, entry.sha256) ->
                ExternalBundleVerifier.REFUSED_REVOKED_VERSION_MESSAGE
            !catalog.isEntryValid(entry, catalogs.officialKeys(catalog)) ->
                ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE
            else -> null
        }
        when {
            refusal != null -> refusal
            id.startsWith(OrpheonRuntime.PROVIDER_PREFIX) || entry.bundleUrl.endsWith(".zip", ignoreCase = true) ->
                installScriptPackage(entry)
            else -> installBundle(host, catalog, entry, isUpdate)
        }
    }

    /** Runs [install] for [id] and shows it as running meanwhile. Returns what [install] returned. */
    private suspend fun shown(id: String, isUpdate: Boolean, install: suspend () -> String?): String? {
        conditions.inFlight[id] = runningPhase(isUpdate, null)
        publish()
        try {
            return install()?.also { Log.w(TAG, "$id is not installed: $it") }
        } finally {
            conditions.inFlight.remove(id)
            publish()
        }
    }

    /** Downloads the bundle of [entry], checks it against the catalog and installs it. */
    private suspend fun installBundle(
        host: PluginHost,
        catalog: CatalogIndex,
        entry: CatalogEntry,
        isUpdate: Boolean,
    ): String? {
        val publisher = catalog.publisherFor(entry)
        val enabled = !isUpdate || wasEnabled(host, entry.id)
        val installer = BundleInstaller(
            repository = host.bundleRepository,
            verifier = BundleVerifier(
                trustedSignerKeys = catalogs.keysFor(catalog, entry),
                compatibilityChecker = host.compatibilityChecker,
            ),
        )
        val outcome = withContext(Dispatchers.IO) {
            installer.install(
                entry = entry,
                localBaseDir = catalog.sourceBaseDir,
                publisherId = publisher?.id ?: entry.publisherId,
                publisherName = publisher?.name ?: CatalogIndex.OFFICIAL_PUBLISHER_NAME,
                publisherKind = (publisher?.kind?.shown() ?: ExtensionPublisherKind.Official).recorded,
            ) { progress ->
                conditions.inFlight[entry.id] = runningPhase(isUpdate, progress)
                publish()
            }
        }
        return when (outcome) {
            is BundleInstallResult.Success -> {
                finish(host, outcome.bundle, isUpdate, enabled)
                null
            }
            is BundleInstallResult.Failure -> {
                Log.w(TAG, "Refused bundle ${entry.id} (${outcome.reasonCode}): ${outcome.detail}")
                outcome.plainMessage
            }
        }
    }

    /** Installs the copy [spec] that the app carries. */
    private suspend fun installAppCopy(host: PluginHost, spec: BundledExtensions.Spec, isUpdate: Boolean): String? {
        val enabled = !isUpdate || wasEnabled(host, spec.id)
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val (tempFile, verified) = BundledExtensions.stageAndVerify(
                    context = context,
                    spec = spec,
                    compatibilityChecker = host.compatibilityChecker,
                )
                try {
                    host.bundleRepository.installVerified(
                        bundleFile = tempFile,
                        verified = verified,
                        publisherId = CatalogIndex.OFFICIAL_PUBLISHER_ID,
                        publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
                        publisherKind = ExtensionPublisherKind.Official.recorded,
                    )
                } finally {
                    tempFile.delete()
                }
            }
        }
        return outcome.fold(
            onSuccess = { bundle ->
                finish(host, bundle, isUpdate, enabled)
                null
            },
            onFailure = { error ->
                Log.w(TAG, "Refused bundled extension ${spec.id}: ${error.message}")
                COULD_NOT_INSTALL
            },
        )
    }

    /** Downloads the `.zip` of a script package, checks it against the catalog and installs it. */
    private suspend fun installScriptPackage(entry: CatalogEntry): String? {
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val tempZip = File(context.cacheDir, "orpheon-catalog-${UUID.randomUUID()}.zip")
                try {
                    download(entry.bundleUrl, tempZip)
                    val expectedSha = entry.sha256.trim().lowercase(Locale.ROOT)
                    require(expectedSha.isEmpty() || BundleVerifier.sha256File(tempZip) == expectedSha) {
                        "Downloaded package checksum mismatch."
                    }
                    OrpheonRuntime.install(tempZip, OrpheonRuntime.catalogSource(entry.id)).getOrThrow()
                } finally {
                    tempZip.delete()
                }
            }
        }
        return outcome.fold(
            onSuccess = { null },
            onFailure = { error ->
                Log.w(TAG, "Refused script package ${entry.id}: ${error.message}")
                if (error is IOException) "Couldn't download the extension." else COULD_NOT_INSTALL
            },
        )
    }

    private fun download(address: String, target: File) {
        // The shared client follows redirects by default.
        val request = Request.Builder()
            .url(address)
            .header("User-Agent", "Spotishit/${BuildConfig.VERSION_NAME}")
            .build()
        SharedHttp.base.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code})")
            target.outputStream().use { out -> response.body.byteStream().copyTo(out) }
        }
    }

    /**
     * Whether the listener has [id] switched on; also true for an extension that is not known yet. To be
     * asked before a new version is written: its signer can be another one, as for each copy that the app
     * carries, and until it is approved a look for extensions takes it for a changed one and switches it off.
     */
    fun wasEnabled(host: PluginHost, id: String): Boolean =
        host.catalog.findById(id)?.let { host.trustStore.isPluginEnabled(it) } ?: true

    private fun runningPhase(isUpdate: Boolean, progress: Float?): ExtensionPhase =
        if (isUpdate) ExtensionPhase.Updating(progress) else ExtensionPhase.Installing(progress)

    /**
     * Approves the bundle that was written to disk, gives it its place and starts it once when it is
     * [enabled]. The version that was replaced sends the song it is busy with to its end before the new
     * one takes its place.
     */
    suspend fun finish(host: PluginHost, installed: InstalledBundle, isUpdate: Boolean, enabled: Boolean) {
        val id = installed.manifest.id
        conditions.revoked.remove(id)
        host.trustStore.approvePlugin(
            packageName = installed.packageName,
            signingCertSha256 = installed.signerKeyHex,
            approvedCapabilities = installed.manifest.capabilitiesMask(),
            enabled = enabled,
        )
        host.bindingManager.clearStatus(id)
        host.dispatcher.forgetTrackMisses(id)
        newSourceOrder.place(host.orderingStore, installed)
        withContext(Dispatchers.IO) { host.refreshDiscoveryAndReconcile() }
        Log.i(TAG, "Installed sandboxed extension $id v${installed.activeVersion}")
        publish()
        scope.launch {
            if (isUpdate) host.bindingManager.unbindAtRest(id, LONGEST_SONG_MS)
            val discovered = host.catalog.findById(id)
            if (discovered != null && host.trustStore.isPluginEnabled(discovered)) startOnce(host, discovered)
        }
    }

    /** Starts [plugin] so that its status is known, and runs the browser check it asks for. */
    private suspend fun startOnce(host: PluginHost, plugin: DiscoveredPlugin) {
        val id = plugin.pluginId
        val started = host.bindingManager.execute<PluginStatus>(
            plugin = plugin,
            operationName = "warm_start",
            timeoutMs = 10_000L,
        ) { session ->
            val status = session.root.status ?: session.initialStatus
            host.bindingManager.recordStatus(id, status)
            PluginHostResult.Success(status)
        }
        when (started) {
            // An extension whose sign-in is a browser check gets it right after installing,
            // so its first song does not wait for it.
            is PluginHostResult.Success ->
                if (!started.value.authenticated && AutomaticChecks.applies(plugin)) AutomaticChecks.runQuietly(context, id)
            is PluginHostResult.Failure -> Log.w(TAG, "Warm start failed for $id: $started")
        }
        publish()
    }

    /**
     * Updates each installed official extension for which this APK carries a newer bundled copy,
     * when automatic updates are on and the extension is not revoked. A fix shipped inside the
     * app (for example a new audio address in an extension's allowed sites) then takes effect
     * when the app starts, instead of waiting for the daily catalog update on an unmetered network.
     */
    suspend fun updateFromAppCopies(host: PluginHost) {
        if (!preferences.autoUpdate) return
        for (spec in BundledExtensions.available(context)) {
            val installed = host.bundleRepository.findInstalled(spec.id) ?: continue
            if (installed.publisherKind != ExtensionPublisherKind.Official.recorded) continue
            if (catalogs.isRevoked(host, spec.id)) continue
            // The app ended after this copy was written and before it was approved.
            if (installed.signerKeyHex == BundledExtensions.signerKey(spec) &&
                host.trustStore.getRecord(installed.packageName)?.revokedDueToCertChange == true
            ) {
                finish(host, installed, isUpdate = true, enabled = true)
            }
            if (!isNewerVersion(spec.version, installed.activeVersion)) continue
            Log.i(TAG, "updating ${spec.id} from ${installed.activeVersion} to the bundled ${spec.version}")
            shown(spec.id, isUpdate = true) { installAppCopy(host, spec, isUpdate = true) }
        }
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
        const val COULD_NOT_INSTALL = "Couldn't install extension."

        /** How long the replaced version of an extension may go on with what it is busy with. */
        const val LONGEST_SONG_MS = 10 * 60_000L
    }
}
