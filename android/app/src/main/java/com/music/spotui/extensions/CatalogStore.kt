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
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.ExtensionCatalogClient
import com.music.spotui.plugin.host.bundle.TrustedExtensionKeys
import com.music.spotui.plugin.host.bundle.VerifiedCatalog
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs

/**
 * The extension catalog in use: where it is read from, the copy kept for a start without a
 * connection, and the keys that its signature and its bundles are checked with.
 *
 * A catalog comes from the network or, for work on extensions, from `extensions-index.json` in the
 * app's own folder. The keys in text files beside such a local catalog are trusted along with it.
 * Reading and fetching block and belong on an I/O thread.
 */
internal class CatalogStore(
    private val context: Context,
    private val preferences: ExtensionPreferences,
    private val trustedKeys: () -> Set<String>,
    private val trustedCatalogKeys: () -> Set<String>,
    private val clockMs: () -> Long,
    private val fetcher: (String, Set<String>) -> VerifiedCatalog,
) {
    private val keptFile = File(context.filesDir, "extensions-catalog-cache.json")
    private val keptSignature = File(context.filesDir, "extensions-catalog-cache.json.sig")

    /** The catalog in use, or null while none was read. */
    @Volatile
    var current: CatalogIndex? = null

    /** Whether the catalog in use was fetched within the last ten minutes. */
    fun isFresh(): Boolean = current != null && abs(clockMs() - preferences.lastFetchMs) < FRESH_MS

    /** The local catalog that is used instead of the one on the network, or null. */
    fun findLocalFile(): File? =
        File(context.filesDir, LOCAL_INDEX_FILE).takeIf { it.isFile }
            ?: context.getExternalFilesDir(null)?.let { File(it, LOCAL_INDEX_FILE) }?.takeIf { it.isFile }

    /** Reads [localFile], or fetches the catalog from the network and keeps a copy of it. */
    fun load(localFile: File?): CatalogIndex {
        if (localFile != null) return readLocal(localFile)
        val address = preferences.catalogAddress ?: ExtensionCatalogClient.DEFAULT_INDEX_URL
        val verified = fetcher(address, catalogKeysNow())
        runCatching {
            keptFile.writeBytes(verified.rawBytes)
            keptSignature.writeText(verified.signatureBase64, StandardCharsets.UTF_8)
            // The fetcher verified this signature; remember it for the next start.
            preferences.verifiedCatalogDigest =
                verifiedDigest(verified.rawBytes, verified.signatureBase64.trim(), catalogKeysNow())
        }
        preferences.lastFetchMs = clockMs()
        return verified.index
    }

    /** Uses the local catalog or the copy kept from the last fetch. A copy that is not trusted is deleted. */
    fun useKept() {
        val local = findLocalFile()
        if (local != null) {
            runCatching {
                current = readLocal(local)
            }.onFailure { err ->
                Log.w(TAG, "Local override catalog rejected: ${err.message}")
            }
            return
        }
        if (!keptFile.isFile) return
        runCatching { readKept() }.fold(
            onSuccess = { current = it },
            onFailure = { err ->
                Log.w(TAG, "Discarding untrusted cached catalog: ${err.message}")
                runCatching { keptFile.delete() }
                runCatching { keptSignature.delete() }
            },
        )
    }

    private fun readKept(): CatalogIndex {
        if (!keptSignature.isFile) {
            throw IOException("Cached catalog signature missing.")
        }
        val rawBytes = keptFile.readBytes()
        val signature = keptSignature.readText(StandardCharsets.UTF_8).trim()
        val keys = catalogKeysNow()
        val digest = verifiedDigest(rawBytes, signature, keys)
        // A catalog whose bytes, signature and keys match the last successful check is not
        // checked again; the signature check is slow on low-end phones.
        if (preferences.verifiedCatalogDigest != digest) {
            if (!ExtensionCatalogClient.verifyCatalogSignature(rawBytes, signature, keys)) {
                throw IOException("Cached catalog signature verification failed.")
            }
            preferences.verifiedCatalogDigest = digest
        }
        return ExtensionCatalogClient.parseIndex(String(rawBytes, StandardCharsets.UTF_8), sourceBaseDir = null)
    }

    private fun readLocal(localFile: File): CatalogIndex {
        val bytes = localFile.readBytes()
        val folder = localFile.parentFile
        val signatureFile = File(folder, "${localFile.name}.sig")
        val keyFile = File(folder, LOCAL_CATALOG_KEY_FILE)
        if (signatureFile.isFile || keyFile.isFile) {
            if (!signatureFile.isFile) {
                throw IOException("Local catalog signature missing.")
            }
            val signature = signatureFile.readText(StandardCharsets.UTF_8).trim()
            val keys = withKeysFrom(folder, LOCAL_CATALOG_KEY_FILE, catalogKeysNow())
            if (!ExtensionCatalogClient.verifyCatalogSignature(bytes, signature, keys)) {
                throw IOException("Local catalog signature verification failed.")
            }
        }
        return ExtensionCatalogClient.parseIndex(String(bytes, StandardCharsets.UTF_8), sourceBaseDir = folder)
    }

    /**
     * Catalog keys trusted in this run. The development key joins the pinned catalog key only in a
     * debug build or while Developer mode is switched on.
     */
    private fun catalogKeysNow(): Set<String> =
        trustedCatalogKeys() +
            TrustedExtensionKeys.catalogKeys(developerMode = preferences.developerMode, debugBuild = BuildConfig.DEBUG)

    /**
     * Official bundle keys trusted for [catalog]. The development key joins the pinned Official key
     * only in a debug build or while Developer mode is switched on.
     */
    fun officialKeys(catalog: CatalogIndex?): Set<String> = withKeysFrom(
        catalog?.sourceBaseDir,
        LOCAL_TRUSTED_KEYS_FILE,
        trustedKeys() +
            TrustedExtensionKeys.officialKeys(developerMode = preferences.developerMode, debugBuild = BuildConfig.DEBUG),
    )

    /** [keys] and those in the text file [name] of [folder], one in each line, in lower case. */
    private fun withKeysFrom(folder: File?, name: String, keys: Set<String>): Set<String> {
        val all = keys.map { it.trim().lowercase(Locale.ROOT) }.toMutableSet()
        val extra = folder?.let { File(it, name) }?.takeIf { it.isFile } ?: return all
        runCatching {
            extra.readLines(StandardCharsets.UTF_8)
                .map { it.trim().lowercase(Locale.ROOT) }
                .filterTo(all) { it.length == 64 }
        }
        return all
    }

    /** The key a bundle of [entry] has to be signed with; none when the entry is not to be trusted. */
    fun keysFor(catalog: CatalogIndex, entry: CatalogEntry): Set<String> {
        val key = entry.signerKey.trim().lowercase(Locale.ROOT)
        if (key.isEmpty() || !catalog.isEntryValid(entry, officialKeys(catalog))) return emptySet()
        return setOf(key)
    }

    /**
     * The copy of [id] that the app itself carries, when it is the one to install: [catalog] does not
     * list the extension, or lists an older version, and the copy is not revoked.
     */
    fun preferredAppCopy(id: String, catalog: CatalogIndex? = current): BundledExtensions.Spec? {
        val copy = BundledExtensions.findAvailable(context, id) ?: return null
        if (catalog?.isBundleRevoked("bundled:${copy.sha256}", copy.sha256) == true) return null
        val entry = catalog?.extensions?.firstOrNull { it.id == id && it.isAvailable }
        return copy.takeIf { entry == null || isNewerVersion(copy.version, entry.version) }
    }

    /** Whether the catalog in use revokes the installed bundle [id]. */
    fun isRevoked(host: PluginHost, id: String): Boolean {
        val catalog = current ?: return false
        val bundle = host.bundleRepository.findInstalled(id) ?: return false
        return catalog.isBundleRevoked(bundle.signerKeyHex, bundle.bundleSha256)
    }

    /** SHA-256 over the catalog bytes, its signature and the trusted keys, as lowercase hex. */
    private fun verifiedDigest(rawBytes: ByteArray, signature: String, keys: Set<String>): String {
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(rawBytes)
        sha.update(0)
        sha.update(signature.toByteArray(StandardCharsets.UTF_8))
        keys.sorted().forEach { key ->
            sha.update(0)
            sha.update(key.toByteArray(StandardCharsets.UTF_8))
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
        const val FRESH_MS = 10L * 60L * 1_000L
        const val LOCAL_INDEX_FILE = "extensions-index.json"
        const val LOCAL_TRUSTED_KEYS_FILE = "extensions-trusted-keys.txt"
        const val LOCAL_CATALOG_KEY_FILE = "extensions-catalog-key.txt"
    }
}
