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

import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.v1.IExtensionStorage
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Host-side [IExtensionStorage] implementation confined to `files/extensions/<id>/data`.
 *
 * Key-value settings are persisted in `kv.json` using atomic temp-file replacement. A changed
 * value is appended to `kv.changes`, one JSON object per line, and `kv.json` is written again once
 * the changes outgrow it: an extension that keeps a value per song changes one of thousands. Files
 * opened through [openFile] are placed under `files/` or `cache/` (for names starting with
 * `"cache/"`). When writes approach [quotaBytes], the oldest files under `cache/` are evicted
 * first; writes that still exceed the quota are refused. Opening an existing file for reading
 * is never refused for quota reasons, so an extension that has reached its quota can still
 * serve the files it already stored and trim them itself.
 */
class ExtensionStorageBroker(
    private val dataDir: File,
    private val quotaBytes: Long = DEFAULT_QUOTA_BYTES,
) : IExtensionStorage.Stub() {

    private val lock = Any()
    private val kvFile = File(dataDir, KV_FILE_NAME)
    private val changesFile = File(dataDir, KV_CHANGES_FILE_NAME)
    private val pendingFile = File(dataDir, "kv.pending")
    private var legacySnapshot = false
    private val filesRoot = File(dataDir, FILES_DIR_NAME)
    private val cacheRoot = File(dataDir, CACHE_DIR_NAME)

    private var loaded = false
    private val kv = linkedMapOf<String, Any>()

    /** Files opened for writing, until [filesUpTo] finds them longer than asked or removed. */
    private val written = LinkedHashSet<File>()

    /** Host-side location of [name] inside the extension's brokered files, for diagnostics. */
    fun hostFile(name: String): File = File(filesRoot, name)

    override fun getString(key: String?, defaultValue: String?): String? = synchronized(lock) {
        if (key.isNullOrEmpty()) return defaultValue
        ensureLoadedLocked()
        when (val v = kv[key]) {
            is String -> v
            null -> defaultValue
            else -> v.toString()
        }
    }

    override fun putString(key: String?, value: String?) {
        synchronized(lock) {
            changeLocked(key, value)
        }
    }

    override fun getBoolean(key: String?, defaultValue: Boolean): Boolean = synchronized(lock) {
        if (key.isNullOrEmpty()) return defaultValue
        ensureLoadedLocked()
        when (val v = kv[key]) {
            is Boolean -> v
            is String -> v.toBooleanStrictOrNull() ?: defaultValue
            else -> defaultValue
        }
    }

    override fun putBoolean(key: String?, value: Boolean) {
        synchronized(lock) {
            changeLocked(key, value)
        }
    }

    override fun getInt(key: String?, defaultValue: Int): Int = synchronized(lock) {
        if (key.isNullOrEmpty()) return defaultValue
        ensureLoadedLocked()
        when (val v = kv[key]) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: defaultValue
            else -> defaultValue
        }
    }

    override fun putInt(key: String?, value: Int) {
        synchronized(lock) {
            changeLocked(key, value)
        }
    }

    override fun getLong(key: String?, defaultValue: Long): Long = synchronized(lock) {
        if (key.isNullOrEmpty()) return defaultValue
        ensureLoadedLocked()
        when (val v = kv[key]) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: defaultValue
            else -> defaultValue
        }
    }

    override fun putLong(key: String?, value: Long) {
        synchronized(lock) {
            changeLocked(key, value)
        }
    }

    override fun remove(key: String?) {
        synchronized(lock) {
            changeLocked(key, null)
        }
    }

    override fun keys(): MutableList<String> = synchronized(lock) {
        ensureLoadedLocked()
        kv.keys.toMutableList()
    }

    override fun clear() = replaceSettings("{}")

    override fun openFile(name: String?, mode: String?): ParcelFileDescriptor? = synchronized(lock) {
        val target = resolveSafeFile(name) ?: return null
        val parsedMode = parseMode(mode) ?: return null
        // MODE_READ_WRITE is MODE_READ_ONLY | MODE_WRITE_ONLY, so the write bit alone tells a
        // write from a read. Testing against MODE_READ_WRITE would also match MODE_READ_ONLY and
        // apply the write quota to plain reads.
        val isWrite = (parsedMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0

        if (isWrite) {
            evictCacheToQuotaLocked()
            if (computeTotalBytesLocked() >= quotaBytes) {
                return null
            }
            target.parentFile?.mkdirs()
        } else if (!target.isFile) {
            return null
        }

        return try {
            val pfd = ParcelFileDescriptor.open(target, parsedMode)
            if (isWrite) {
                written += target
            } else {
                target.setLastModified(System.currentTimeMillis())
            }
            pfd
        } catch (_: IOException) {
            null
        }
    }

    /** Names of the files the extension opened for writing that hold no more than [bytes] so far. */
    fun filesUpTo(bytes: Long): List<String> = synchronized(lock) {
        written.removeAll { !it.isFile || it.length() > bytes }
        written.map { it.name }
    }

    override fun deleteFile(name: String?): Boolean = synchronized(lock) {
        val target = resolveSafeFile(name) ?: return false
        target.isFile && target.delete()
    }

    override fun listFiles(prefix: String?): MutableList<String> = synchronized(lock) {
        val normalizedPrefix = prefix.orEmpty().trim().replace('\\', '/').trimStart('/')
        val results = mutableListOf<String>()
        collectRelativeFiles(filesRoot, "", results)
        collectRelativeFiles(cacheRoot, "cache/", results)
        results.filter { normalizedPrefix.isEmpty() || it.startsWith(normalizedPrefix) }
            .sorted()
            .toMutableList()
    }

    override fun fileSize(name: String?): Long = synchronized(lock) {
        val target = resolveSafeFile(name) ?: return -1L
        if (target.isFile) target.length() else -1L
    }

    override fun totalBytes(): Long = synchronized(lock) {
        computeTotalBytesLocked()
    }

    /** Reloads KV state from disk (used when the host updates auth cookies outside the isolated process). */
    fun reloadFromDisk() = synchronized(lock) {
        loaded = false
        kv.clear()
    }

    /** All settings as the text of a JSON object, or null when the extension has stored none yet. */
    fun settingsJson(): String? = synchronized(lock) {
        if (!kvFile.isFile && !changesFile.isFile && !pendingFile.exists()) return null
        ensureLoadedLocked()
        kvJsonLocked()
    }

    /** Replaces all settings by those of [json], the text of a JSON object. */
    fun replaceSettings(json: String) = synchronized(lock) {
        val settings = JSONObject(json)
        ensureLoadedLocked()
        updateLocked {
            kv.clear()
            readLocked(settings)
            persistKvLocked()
        }
    }

    /** A failed write must not leave a value visible only in this broker's cache. */
    private inline fun updateLocked(write: () -> Unit) {
        try {
            write()
        } catch (failure: Throwable) {
            loaded = false
            kv.clear()
            throw failure
        }
    }

    private fun parseSnapshot(file: File, text: String): JSONObject? = try {
        JSONObject(text)
    } catch (bad: org.json.JSONException) {
        // Keep malformed data for recovery. Transient read errors must still abort the load.
        val saved = File(dataDir, file.name + ".invalid-" + java.util.UUID.randomUUID())
        if (!file.renameTo(saved)) throw IOException("Cannot preserve invalid settings", bad)
        null
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        kv.clear()
        if (changesFile.exists() && !changesFile.isFile) throw IOException("Invalid settings journal")
        if (pendingFile.exists()) {
            if (!pendingFile.isFile) throw IOException("Invalid pending settings")
            val candidate = pendingFile.readText(StandardCharsets.UTF_8)
            if (parseSnapshot(pendingFile, candidate) != null) finishSnapshotLocked()
        }
        if (kvFile.exists() && !kvFile.isFile) throw IOException("Invalid settings file")
        val base = if (kvFile.isFile) kvFile.readText(StandardCharsets.UTF_8) else "{}"
        val parsed = parseSnapshot(kvFile, base)
        readLocked(parsed ?: JSONObject())
        // R6/R7 used this prefix for complete snapshots, even if journal cleanup had failed.
        legacySnapshot = parsed != null && base.startsWith("  \n")
        if (!legacySnapshot && changesFile.isFile) {
            changesFile.forEachLine(StandardCharsets.UTF_8) { line ->
                if (line.isNotBlank()) runCatching { readLocked(JSONObject(line)) }
            }
        }
        loaded = true
    }

    /** Takes over the entries of [settings]; an entry without a value removes the key. */
    private fun readLocked(settings: JSONObject) {
        for (key in settings.keys()) {
            val value = settings.opt(key)
            if (value == null || value == JSONObject.NULL) kv.remove(key) else kv[key] = value
        }
    }

    /** Store a small change separately. Removing a key must also erase its older values. */
    private fun changeLocked(key: String?, value: Any?) {
        if (key.isNullOrEmpty()) return
        ensureLoadedLocked()
        if (kv[key] == value) return
        updateLocked {
            if (value == null) {
                kv.remove(key)
                persistKvLocked()
            } else {
                kv[key] = value
                val change = JSONObject().put(key, value)
                // A leading newline separates this record from a torn final line.
                val bytes = ("\n" + change.toString()).toByteArray(StandardCharsets.UTF_8)
                val limit = maxOf(kvFile.length(), MIN_REWRITE_BYTES)
                if (legacySnapshot || bytes.size.toLong() > limit - changesFile.length()) {
                    persistKvLocked()
                } else {
                    appendLocked(bytes)
                }
            }
        }
    }

    private fun appendLocked(bytes: ByteArray) {
        dataDir.mkdirs()
        java.io.FileOutputStream(changesFile, true).use { stream ->
            val start = stream.channel.size()
            try {
                stream.write(bytes)
                stream.fd.sync()
            } catch (failure: IOException) {
                try {
                    stream.channel.truncate(start)
                    stream.fd.sync()
                } catch (rollback: IOException) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
        }
    }

    private fun kvJsonLocked(): String = JSONObject(kv as Map<*, *>).toString()

    private fun persistKvLocked() {
        dataDir.mkdirs()
        if (kvFile.exists() && !kvFile.isFile) throw IOException("Invalid settings file")
        if (changesFile.exists() && !changesFile.isFile) throw IOException("Invalid settings journal")
        val tmp = File.createTempFile(".kv-", ".tmp", dataDir)
        try {
            java.io.FileOutputStream(tmp).use { stream ->
                stream.write(kvJsonLocked().toByteArray(StandardCharsets.UTF_8))
                stream.fd.sync()
            }
            if (changesFile.exists()) {
                // Publish the complete snapshot as the recovery record before retiring the
                // journal. A restart can finish either step without replaying deleted values.
                moveLocked(tmp, pendingFile)
                finishSnapshotLocked()
            } else {
                moveLocked(tmp, kvFile)
            }
            legacySnapshot = false
        } finally {
            tmp.delete()
        }
    }

    private fun finishSnapshotLocked() {
        if (kvFile.exists() && !kvFile.isFile) throw IOException("Invalid settings file")
        if (changesFile.exists() && (!changesFile.isFile || !changesFile.delete())) {
            throw IOException("Cannot retire settings journal")
        }
        moveLocked(pendingFile, kvFile)
    }

    private fun moveLocked(from: File, to: File) {
        java.nio.file.Files.move(
            from.toPath(), to.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    }

    internal fun resolveSafeFile(rawName: String?): File? {
        if (rawName.isNullOrBlank()) return null
        val normalized = rawName.trim().replace('\\', '/')
        if (normalized.startsWith("/") || normalized.contains('\u0000')) return null
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || !SAFE_SEGMENT.matches(it) }) {
            return null
        }
        val isCache = segments.first() == CACHE_DIR_NAME
        val baseDir = if (isCache) cacheRoot else filesRoot
        val relPath = if (isCache) segments.drop(1).joinToString("/") else segments.joinToString("/")
        if (relPath.isEmpty()) return null
        val target = File(baseDir, relPath).canonicalFile
        val canonicalBase = baseDir.canonicalFile
        if (!target.path.startsWith(canonicalBase.path + File.separator)) return null
        return target
    }

    private fun parseMode(mode: String?): Int? = when (mode?.trim()?.lowercase()) {
        "r" -> ParcelFileDescriptor.MODE_READ_ONLY
        "w" -> ParcelFileDescriptor.MODE_WRITE_ONLY or
            ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_TRUNCATE
        "rw" -> ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
        "rwt" -> ParcelFileDescriptor.MODE_READ_WRITE or
            ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_TRUNCATE
        "wa" -> ParcelFileDescriptor.MODE_WRITE_ONLY or
            ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_APPEND
        else -> null
    }

    private fun collectRelativeFiles(dir: File, prefix: String, out: MutableList<String>) {
        if (!dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            val rel = prefix + child.name
            if (child.isDirectory) {
                collectRelativeFiles(child, "$rel/", out)
            } else if (child.isFile) {
                out += rel
            }
        }
    }

    private fun computeTotalBytesLocked(): Long {
        var total = 0L
        total += kvFile.length() + changesFile.length() + pendingFile.length()
        total += directorySize(filesRoot)
        total += directorySize(cacheRoot)
        return total
    }

    private fun directorySize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var sum = 0L
        for (file in dir.walkTopDown()) {
            if (file.isFile) sum += file.length()
        }
        return sum
    }

    private fun evictCacheToQuotaLocked() {
        var total = computeTotalBytesLocked()
        if (total < quotaBytes || !cacheRoot.isDirectory) return
        val cacheFiles = cacheRoot.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.lastModified() }
            .toList()
        for (file in cacheFiles) {
            if (total < quotaBytes) break
            val size = file.length()
            if (file.delete()) {
                total -= size
            }
        }
    }

    companion object {
        /**
         * Per-extension storage limit. Extensions that keep whole audio files for instant
         * starts manage their own least-recently-used limit (the Sidify extension defaults to
         * 512 MB); this limit sits above those so the extension's own trimming runs first and
         * the host limit only stops runaway growth.
         */
        const val DEFAULT_QUOTA_BYTES: Long = 1024L * 1024L * 1024L
        private const val KV_FILE_NAME = "kv.json"
        private const val KV_CHANGES_FILE_NAME = "kv.changes"

        /** Changes up to this size are kept in their own file also when `kv.json` is smaller. */
        private const val MIN_REWRITE_BYTES = 16L * 1024L
        private const val FILES_DIR_NAME = "files"
        private const val CACHE_DIR_NAME = "cache"
        private val SAFE_SEGMENT = Regex("^[A-Za-z0-9._-]{1,128}$")
    }
}
