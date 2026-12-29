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
package com.music.spotui.plugin.host.bundle

import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * An installed sandboxed extension bundle on disk under `files/extensions/<id>/`.
 */
data class InstalledBundle(
    val manifest: BundleManifest,
    val signerKeyHex: String,
    val bundleSha256: String,
    val activeVersion: String,
    val previousVersion: String?,
    val activeDir: File,
    val dataDir: File,
    val iconFile: File?,
    val dexFiles: List<File>,
    val installedAtEpochMs: Long = 0L,
    val publisherId: String? = null,
    val publisherName: String? = null,
    val publisherKind: String? = null,
) {
    val packageName: String get() = BundleRepository.bundlePackageName(manifest.id)
}

/**
 * Manages atomic installation, one-version rollback, discovery, data storage brokers, and
 * complete removal of sandboxed extension bundles inside `files/extensions/`.
 * [onNew] is told the id of an extension that is installed without data of an earlier installation.
 */
class BundleRepository(
    val rootDir: File,
    private val storageQuotaBytes: Long = ExtensionStorageBroker.DEFAULT_QUOTA_BYTES,
    private val onNew: (String) -> Unit = {},
) {
    private val lock = Any()
    private val storageBrokers = ConcurrentHashMap<String, ExtensionStorageBroker>()

    /** Returns the [ExtensionStorageBroker] for [extensionId], creating its data directory lazily. */
    fun storageBrokerFor(extensionId: String): ExtensionStorageBroker =
        storageBrokers.computeIfAbsent(extensionId) {
            ExtensionStorageBroker(dataDirFor(extensionId), storageQuotaBytes)
        }

    /** Returns `files/extensions/<id>/data`. */
    fun dataDirFor(extensionId: String): File = File(extensionDirFor(extensionId), DATA_DIR_NAME)

    /** Returns `files/extensions/<id>`. */
    fun extensionDirFor(extensionId: String): File = File(rootDir, sanitizeDirSegment(extensionId))

    /** Lists all valid installed sandboxed bundles. */
    fun listInstalled(): List<InstalledBundle> = synchronized(lock) {
        if (!rootDir.isDirectory) return emptyList()
        val children = rootDir.listFiles() ?: return emptyList()
        children.mapNotNull { dir ->
            if (!dir.isDirectory) null else runCatching { readInstalledLocked(dir) }.getOrNull()
        }.sortedBy { it.manifest.id }
    }

    /** Looks up an installed sandboxed bundle by [extensionId]. */
    fun findInstalled(extensionId: String): InstalledBundle? = synchronized(lock) {
        val dir = extensionDirFor(extensionId)
        if (!dir.isDirectory) return null
        runCatching { readInstalledLocked(dir) }.getOrNull()
    }

    /**
     * Atomically extracts a verified [bundleFile] into `files/extensions/<id>/<version>/`,
     * updates `current.json`, keeps at most one previous version for rollback, and preserves
     * `files/extensions/<id>/data/` (settings and sign-in).
     */
    @Throws(IOException::class)
    fun installVerified(
        bundleFile: File,
        verified: BundleVerificationResult.Valid,
        installedAtMs: Long = System.currentTimeMillis(),
        publisherId: String? = null,
        publisherName: String? = null,
        publisherKind: String? = null,
    ): InstalledBundle = synchronized(lock) {
        val id = verified.manifest.id
        val version = verified.manifest.version
        val extDir = extensionDirFor(id).apply { mkdirs() }
        if (dataDirFor(id).mkdirs()) onNew(id)
        val existing = readInstalledLocked(extDir)
        val previousVersion = existing?.activeVersion?.takeIf { it != version }

        val versionDirName = sanitizeDirSegment(version)
        val stagingDir = File(extDir, ".staging-${UUID.randomUUID()}")
        stagingDir.mkdirs()

        try {
            extractBundleEntries(bundleFile, stagingDir, verified)
            val destination = File(extDir, versionDirName)
            val metadata = File(extDir, CURRENT_META_FILE)
            require(validVersionDir(versionDirName))
            val transaction = JSONObject()
                .put("version", versionDirName)
                .put("nonce", UUID.randomUUID().toString())
                .put("existing", destination.exists())
                .put("previous", if (metadata.isFile) metadata.readText() else "")
            val journal = File(extDir, JOURNAL)
            durableReplace(journal, transaction.toString().toByteArray())
            try {
                if (transaction.getBoolean("existing")) {
                    check(destination.renameTo(File(extDir, ".replaced-" + transaction.getString("nonce"))))
                }
                check(stagingDir.renameTo(destination))
            val meta = JSONObject().apply {
                put("id", id)
                put("activeVersion", version)
                if (previousVersion != null) {
                    put("previousVersion", previousVersion)
                    existing?.let {
                        put("previousSignerKey", it.signerKeyHex)
                        put("previousBundleSha256", it.bundleSha256)
                    }
                }
                put("signerKey", verified.signerKeyHex)
                put("bundleSha256", verified.bundleSha256)
                put("dexEntries", JSONArray(verified.dexEntryNames))
                put("hasIcon", verified.hasIcon)
                put("installedAtEpochMs", installedAtMs)
                if (!publisherId.isNullOrBlank()) put("publisherId", publisherId)
                if (!publisherName.isNullOrBlank()) put("publisherName", publisherName)
                if (!publisherKind.isNullOrBlank()) put("publisherKind", publisherKind)
            }
            writeCurrentMetaAtomic(extDir, meta)
                checkNotNull(readInstalledLocked(extDir, recover = false)) { "Installation did not pass readback" }
                check(journal.delete()) { "Could not commit installation" }
            } catch (error: Throwable) {
                try { recoverInstall(extDir) } catch (rollback: Throwable) { error.addSuppressed(rollback) }
                throw error
            }

            // Keep only the active version, at most one previous version, data/, and current.json.
            val keepNames = buildSet {
                add(CURRENT_META_FILE)
                add(DATA_DIR_NAME)
                add(versionDirName)
                if (previousVersion != null) add(sanitizeDirSegment(previousVersion))
            }
            extDir.listFiles()?.forEach { child ->
                if (child.name !in keepNames) {
                    child.deleteRecursively()
                }
            }

            return readInstalledLocked(extDir)
                ?: throw IOException("Installed extension could not be read back after commit")
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    private fun validVersionDir(name: String) =
        name.isNotBlank() && name == sanitizeDirSegment(name) && !name.startsWith(".") &&
            name != DATA_DIR_NAME && name != CURRENT_META_FILE

    private fun recoverInstall(dir: File) {
        val journal = File(dir, JOURNAL)
        if (!journal.exists()) return
        val tx = JSONObject(journal.readText())
        val version = tx.getString("version")
        require(validVersionDir(version))
        val nonce = UUID.fromString(tx.getString("nonce"))
        val target = File(dir, version)
        val old = File(dir, ".replaced-$nonce")
        val rejected = File(dir, ".withdrawn-$nonce")
        val prior = tx.getBoolean("existing")
        if (old.exists() || !prior) {
            if (target.exists()) {
                if (rejected.exists()) check(rejected.deleteRecursively()) { "Cannot clear withdrawn install" }
                check(target.renameTo(rejected)) { "Cannot withdraw interrupted install" }
            }
            if (prior) check(old.renameTo(target)) { "Previous extension retained at $old" }
        }
        if (prior) check(target.isDirectory)
        val meta = File(dir, CURRENT_META_FILE)
        val previous = tx.getString("previous")
        if (previous.isEmpty()) check(!meta.exists() || meta.delete())
        else durableReplace(meta, previous.toByteArray())
        check(journal.delete())
        if (rejected.exists()) rejected.deleteRecursively()
    }

    /**
     * Rolls [extensionId] back to its preserved previous version if one exists.
     * Returns the restored [InstalledBundle], or `null` when no previous version is available.
     */
    fun rollback(extensionId: String): InstalledBundle? = synchronized(lock) {
        val extDir = extensionDirFor(extensionId)
        val current = readInstalledLocked(extDir) ?: return null
        val prev = current.previousVersion ?: return null
        val prevDir = File(extDir, sanitizeDirSegment(prev))
        val prevManifestFile = File(prevDir, BundleVerifier.MANIFEST_ENTRY)
        if (!prevDir.isDirectory || !prevManifestFile.isFile) return null
        val prevDex = prevDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".dex") }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        if (prevDex.isEmpty()) return null

        val storedMeta = runCatching {
            JSONObject(File(extDir, CURRENT_META_FILE).readText())
        }.getOrNull()
        val prevSigner = storedMeta?.optString("previousSignerKey")?.trim()?.takeIf { it.isNotEmpty() }
            ?: current.signerKeyHex
        val prevSha = storedMeta?.optString("previousBundleSha256")?.trim()?.takeIf { it.isNotEmpty() }
            ?: current.bundleSha256
        val meta = JSONObject().apply {
            put("id", current.manifest.id)
            put("activeVersion", prev)
            put("signerKey", prevSigner)
            put("bundleSha256", prevSha)
            put("dexEntries", JSONArray(prevDex))
            put("hasIcon", File(prevDir, BundleVerifier.ICON_ENTRY).isFile)
            put("installedAtEpochMs", System.currentTimeMillis())
            if (!current.publisherId.isNullOrBlank()) put("publisherId", current.publisherId)
            if (!current.publisherName.isNullOrBlank()) put("publisherName", current.publisherName)
            if (!current.publisherKind.isNullOrBlank()) put("publisherKind", current.publisherKind)
        }
        writeCurrentMetaAtomic(extDir, meta)
        File(extDir, sanitizeDirSegment(current.activeVersion)).deleteRecursively()
        readInstalledLocked(extDir)
    }

    /** Removes the entire `files/extensions/<id>/` directory (code, data, settings, cache, sign-in). */
    fun uninstall(extensionId: String): Boolean = synchronized(lock) {
        storageBrokers.remove(extensionId)
        val extDir = extensionDirFor(extensionId)
        if (!extDir.exists()) return false
        extDir.deleteRecursively()
    }

    private fun extractBundleEntries(
        bundleFile: File,
        stagingDir: File,
        verified: BundleVerificationResult.Valid,
    ) {
        ZipFile(bundleFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (name == BundleVerifier.SIGNATURE_ENTRY) continue
                val dest = File(stagingDir, name).canonicalFile
                if (!dest.path.startsWith(stagingDir.canonicalFile.path + File.separator)) {
                    throw IOException("Unsafe bundle entry path: $name")
                }
                dest.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output)
                        output.flush()
                    }
                }
            }
        }
        val primaryManifest = File(stagingDir, BundleVerifier.MANIFEST_ENTRY)
        val altManifest = File(stagingDir, BundleVerifier.ALT_MANIFEST_ENTRY)
        if (!primaryManifest.isFile && altManifest.isFile) {
            altManifest.copyTo(primaryManifest, overwrite = true)
        }
        for (dex in verified.dexEntryNames) {
            if (!File(stagingDir, dex).isFile) {
                throw IOException("Missing extracted dex: $dex")
            }
        }
    }

    private fun writeCurrentMetaAtomic(extDir: File, meta: JSONObject) {
        val target = File(extDir, CURRENT_META_FILE)
            durableReplace(target, meta.toString(2).toByteArray())
        }

        private fun durableReplace(target: File, bytes: ByteArray) {
            val tmp = File.createTempFile(".pending-", ".tmp", target.parentFile)
            try {
                java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }

    private fun readInstalledLocked(extDir: File, recover: Boolean = true): InstalledBundle? {
        if (recover) runCatching { recoverInstall(extDir) }
        val metaFile = File(extDir, CURRENT_META_FILE)
        if (!metaFile.isFile) return null
        return runCatching {
            // These files are small and read several times at a start. Reading their bytes takes only
            // their own size, where reading text through a reader takes about 25 KB for each file.
            val meta = JSONObject(metaFile.readBytes().decodeToString())
            val activeVersion = meta.optString("activeVersion").trim()
            if (activeVersion.isEmpty()) return null
            val activeDir = File(extDir, sanitizeDirSegment(activeVersion))
            val manifestFile = File(activeDir, BundleVerifier.MANIFEST_ENTRY).takeIf { it.isFile }
                ?: File(activeDir, BundleVerifier.ALT_MANIFEST_ENTRY)
            if (!manifestFile.isFile) return null
            val manifest = BundleManifest.parse(manifestFile.readBytes().decodeToString())
            val dexArray = meta.optJSONArray("dexEntries")
            val dexFiles = mutableListOf<File>()
            if (dexArray != null) {
                for (i in 0 until dexArray.length()) {
                    val dexFile = File(activeDir, dexArray.optString(i))
                    if (dexFile.isFile) dexFiles += dexFile
                }
            }
            if (dexFiles.isEmpty()) return null
            val iconFile = File(activeDir, BundleVerifier.ICON_ENTRY).takeIf { it.isFile }
            InstalledBundle(
                manifest = manifest,
                signerKeyHex = meta.optString("signerKey").trim(),
                bundleSha256 = meta.optString("bundleSha256").trim(),
                activeVersion = activeVersion,
                previousVersion = meta.optString("previousVersion").trim().takeIf { it.isNotEmpty() },
                activeDir = activeDir,
                dataDir = File(extDir, DATA_DIR_NAME),
                iconFile = iconFile,
                dexFiles = dexFiles,
                installedAtEpochMs = meta.optLong("installedAtEpochMs", 0L),
                publisherId = meta.optString("publisherId").trim().takeIf { it.isNotEmpty() },
                publisherName = meta.optString("publisherName").trim().takeIf { it.isNotEmpty() },
                publisherKind = meta.optString("publisherKind").trim().takeIf { it.isNotEmpty() },
            )
        }.getOrNull()
    }

    companion object {
        const val BUNDLE_PACKAGE_PREFIX = "bundle:"
        private const val JOURNAL = ".install-undo.json"
        private const val CURRENT_META_FILE = "current.json"
        private const val DATA_DIR_NAME = "data"

        fun bundlePackageName(extensionId: String): String = "$BUNDLE_PACKAGE_PREFIX$extensionId"

        internal fun sanitizeDirSegment(raw: String): String =
            raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}

/**
 * [PluginDiscoverySource] exposing installed sandboxed bundles from [BundleRepository]
 * alongside APK plugins so the rest of the plugin host treats them uniformly.
 */
class BundleDiscoverySource(
    private val repository: BundleRepository,
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
) : PluginDiscoverySource {

    override fun discoverInstalled(): List<DiscoveredPlugin> =
        repository.listInstalled().map { bundle ->
            val m = bundle.manifest
            val compat = compatibilityChecker.check(m.apiVersion, m.minHostApiVersion)
            val errors = m.validate().toMutableList()
            if (bundle.signerKeyHex.isBlank()) {
                errors += "Missing bundle signer key"
            }
            DiscoveredPlugin(
                pluginId = m.id,
                packageName = bundle.packageName,
                serviceClassName = m.entryClass,
                displayName = m.name,
                description = m.description.ifBlank { m.tagline },
                author = m.author,
                versionName = m.version,
                versionCode = m.versionCode,
                apiVersion = m.apiVersion,
                minHostApiVersion = m.minHostApiVersion,
                capabilities = m.capabilitiesMask(),
                dangerousModeRequested = false,
                signingCertSha256 = bundle.signerKeyHex,
                signingCertDigests = setOf(bundle.signerKeyHex),
                compatibility = compat,
                validationErrors = errors,
                defaultPriority = m.defaultPriority,
                supportsWifi = m.supportsWifi,
                supportsCellular = m.supportsCellular,
                supportedQualities = m.supportedQualities,
                uid = null,
                isSandboxedBundle = true,
                bundleDirPath = bundle.activeDir.absolutePath,
                bundleEntryClass = m.entryClass,
                allowedSites = m.sites,
                listenerSites = m.listenerSites,
                declaresLossless = m.lossless,
                hostAccounts = m.hostAccounts,
                signInRequirement = m.signIn,
                signInUrl = m.signInUrl,
                signInDoneUrlPrefix = m.signInDoneUrlPrefix,
                signInRuntimeUrl = m.signInRuntimeUrl,
                signInCapture = m.signInCapture,
                signInHint = m.signInHint,
                setup = m.setup,
            )
        }
}

/** Combines multiple [PluginDiscoverySource] instances (APK discovery + installed bundles). */
class CompositePluginDiscoverySource(
    private val sources: List<PluginDiscoverySource>,
) : PluginDiscoverySource {
    override fun discoverInstalled(): List<DiscoveredPlugin> =
        sources.flatMap { it.discoverInstalled() }
}
