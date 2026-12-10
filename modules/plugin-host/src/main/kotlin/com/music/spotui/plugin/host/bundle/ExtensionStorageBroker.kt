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
 * Key-value settings are persisted in `kv.json` using atomic temp-file replacement. Files
 * opened through [openFile] are placed under `files/` or `cache/` (for names starting with
 * `"cache/"`). When writes approach [quotaBytes], the oldest files under `cache/` are evicted
 * first; writes that still exceed the quota are refused.
 */
class ExtensionStorageBroker(
    private val dataDir: File,
    private val quotaBytes: Long = DEFAULT_QUOTA_BYTES,
) : IExtensionStorage.Stub() {

    private val lock = Any()
    private val kvFile = File(dataDir, KV_FILE_NAME)
    private val filesRoot = File(dataDir, FILES_DIR_NAME)
    private val cacheRoot = File(dataDir, CACHE_DIR_NAME)

    private var loaded = false
    private val kv = linkedMapOf<String, Any>()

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
            if (key.isNullOrEmpty()) return
            ensureLoadedLocked()
            if (value == null) kv.remove(key) else kv[key] = value
            persistKvLocked()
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
            if (key.isNullOrEmpty()) return
            ensureLoadedLocked()
            kv[key] = value
            persistKvLocked()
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
            if (key.isNullOrEmpty()) return
            ensureLoadedLocked()
            kv[key] = value
            persistKvLocked()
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
            if (key.isNullOrEmpty()) return
            ensureLoadedLocked()
            kv[key] = value
            persistKvLocked()
        }
    }

    override fun remove(key: String?) {
        synchronized(lock) {
            if (key.isNullOrEmpty()) return
            ensureLoadedLocked()
            if (kv.remove(key) != null) {
                persistKvLocked()
            }
        }
    }

    override fun keys(): MutableList<String> = synchronized(lock) {
        ensureLoadedLocked()
        kv.keys.toMutableList()
    }

    override fun clear() = synchronized(lock) {
        ensureLoadedLocked()
        kv.clear()
        persistKvLocked()
    }

    override fun openFile(name: String?, mode: String?): ParcelFileDescriptor? = synchronized(lock) {
        val target = resolveSafeFile(name) ?: return null
        val parsedMode = parseMode(mode) ?: return null
        val isWrite = (parsedMode and (ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_READ_WRITE)) != 0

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
            if (!isWrite) {
                target.setLastModified(System.currentTimeMillis())
            }
            pfd
        } catch (_: IOException) {
            null
        }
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

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!kvFile.isFile) return
        runCatching {
            val obj = JSONObject(kvFile.readText(StandardCharsets.UTF_8))
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                if (v != null && v != JSONObject.NULL) {
                    kv[k] = v
                }
            }
        }
    }

    private fun persistKvLocked() {
        dataDir.mkdirs()
        val obj = JSONObject()
        for ((k, v) in kv) {
            obj.put(k, v)
        }
        val tmp = File(dataDir, "$KV_FILE_NAME.tmp")
        tmp.writeText(obj.toString(), StandardCharsets.UTF_8)
        if (!tmp.renameTo(kvFile)) {
            kvFile.delete()
            tmp.renameTo(kvFile)
        }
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
        if (kvFile.isFile) total += kvFile.length()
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
        const val DEFAULT_QUOTA_BYTES: Long = 200L * 1024L * 1024L
        private const val KV_FILE_NAME = "kv.json"
        private const val FILES_DIR_NAME = "files"
        private const val CACHE_DIR_NAME = "cache"
        private val SAFE_SEGMENT = Regex("^[A-Za-z0-9._-]{1,128}$")
    }
}
