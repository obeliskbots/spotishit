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
package com.music.spotui.plugin.host.media

import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.host.callback.MediaCacheWarmer
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Host-side 300 MB LRU intro prefix cache for extension providers. Extensions write initial
 * audio bytes through [MediaCacheWarmer.openPrefix], and playback reads matching prefixes
 * through [lookup] + [IntroPrefixDataSource] before continuing over the upstream source.
 */
class HostIntroCache(
    private val cacheDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : MediaCacheWarmer {

    /** Verified cached audio intro prefix on disk. */
    data class CachedIntro(
        val file: File,
        val sizeBytes: Long,
    )

    private val lock = Any()
    private val inFlight = ConcurrentHashMap<String, Boolean>()
    private val writerThreads: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "spotishit-intro-cache-${threadSeq.incrementAndGet()}").apply { isDaemon = true }
    }

    init {
        cacheDir.mkdirs()
    }

    override fun openPrefix(
        plugin: DiscoveredPlugin,
        cacheKey: String,
        qualityTier: String,
        expectedBytes: Long,
    ): ParcelFileDescriptor? {
        if (cacheKey.isBlank() || expectedBytes <= 0L || expectedBytes > maxEntryBytes) return null
        val namespacedKey = scopedKey(plugin.pluginId, cacheKey)
        if (lookupRaw(namespacedKey) != null || lookupRaw(cacheKey) != null) {
            return null
        }
        val hash = sha256Hex(namespacedKey)
        if (inFlight.putIfAbsent(hash, true) != null) return null

        val pipe = try {
            ParcelFileDescriptor.createReliablePipe()
        } catch (_: Throwable) {
            inFlight.remove(hash)
            return null
        }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        writerThreads.execute {
            val part = File(cacheDir, "$hash.part")
            val dest = File(cacheDir, "$hash.intro")
            var written = 0L
            try {
                cacheDir.mkdirs()
                ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                    FileOutputStream(part).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            val remaining = maxEntryBytes - written
                            if (remaining <= 0L) break
                            val toWrite = minOf(read.toLong(), remaining).toInt()
                            out.write(buffer, 0, toWrite)
                            written += toWrite
                        }
                    }
                }
                if (written >= MIN_VALID_PREFIX_BYTES) {
                    synchronized(lock) {
                        if (dest.exists()) dest.delete()
                        if (!part.renameTo(dest)) {
                            part.copyTo(dest, overwrite = true)
                            part.delete()
                        }
                        dest.setLastModified(clockMs())
                        evictLocked()
                    }
                } else {
                    part.delete()
                }
            } catch (_: Throwable) {
                runCatching { part.delete() }
            } finally {
                runCatching { readEnd.close() }
                inFlight.remove(hash)
            }
        }
        return writeEnd
    }

    /** Stores [bytes] synchronously under [cacheKey] (primarily for host tests and local imports). */
    fun put(cacheKey: String, bytes: ByteArray, pluginId: String? = null) {
        if (cacheKey.isBlank() || bytes.size < MIN_VALID_PREFIX_BYTES || bytes.size > maxEntryBytes) return
        val effectiveKey = if (pluginId.isNullOrBlank()) cacheKey else scopedKey(pluginId, cacheKey)
        val hash = sha256Hex(effectiveKey)
        val dest = File(cacheDir, "$hash.intro")
        val part = File(cacheDir, "$hash.part")
        synchronized(lock) {
            cacheDir.mkdirs()
            FileOutputStream(part).use { it.write(bytes) }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            dest.setLastModified(clockMs())
            evictLocked()
        }
    }

    /** Looks up a cached intro prefix by scoped ([pluginId] + [cacheKey]) or raw [cacheKey]. */
    fun lookup(cacheKey: String?, pluginId: String? = null): CachedIntro? {
        if (cacheKey.isNullOrBlank()) return null
        if (!pluginId.isNullOrBlank()) {
            lookupRaw(scopedKey(pluginId, cacheKey))?.let { return it }
        }
        return lookupRaw(cacheKey)
    }

    /** Returns the total byte footprint of committed intro files. */
    fun totalBytes(): Long = synchronized(lock) {
        committedFilesLocked().sumOf { it.length() }
    }

    /** Removes all cached intro files. */
    fun clear() {
        synchronized(lock) {
            cacheDir.listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    private fun lookupRaw(rawKey: String): CachedIntro? {
        val hash = sha256Hex(rawKey)
        val file = File(cacheDir, "$hash.intro")
        synchronized(lock) {
            if (!file.isFile) return null
            val len = file.length()
            if (len < MIN_VALID_PREFIX_BYTES) {
                file.delete()
                return null
            }
            file.setLastModified(clockMs())
            return CachedIntro(file = file, sizeBytes = len)
        }
    }

    private fun evictLocked() {
        val files = committedFilesLocked().sortedBy { it.lastModified() }.toMutableList()
        var total = files.sumOf { it.length() }
        var index = 0
        while (total > maxBytes && index < files.size) {
            val victim = files[index++]
            val size = victim.length()
            if (victim.delete()) {
                total -= size
            }
        }
    }

    private fun committedFilesLocked(): List<File> =
        cacheDir.listFiles { _, name -> name.endsWith(".intro") }?.toList().orEmpty()

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 300L * 1024L * 1024L
        const val DEFAULT_MAX_ENTRY_BYTES: Long = 4L * 1024L * 1024L
        private const val MIN_VALID_PREFIX_BYTES: Int = 1024
        private val threadSeq = AtomicInteger(0)

        fun scopedKey(pluginId: String, cacheKey: String): String = "$pluginId|$cacheKey"

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xff
                    if (v < 16) append('0')
                    append(v.toString(16))
                }
            }
        }
    }
}
