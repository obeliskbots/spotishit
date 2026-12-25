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

package com.music.spotui.data.preferences

import com.music.spotui.data.AtomicFiles
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.MusicFolder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/*
 * The download index maps a song id to the stored file that backs it. It lives in the
 * app's private `downloads` directory as `index.json` plus `index.json.tmp`, and every
 * write goes to the temporary file first so an interrupted save cannot truncate the
 * index. Files that are no longer referenced (partial downloads, stale temporary files)
 * are swept when the index is loaded.
 */
private const val INDEX_NAME = "index.json"
private const val INDEX_TMP = "index.json.tmp"
private const val INDEX_DROPPED = "index.json.dropped"
private const val INDEX_VERSION = 2
private const val LOG_TAG = "DownloadIndex"

/**
 * One entry removed from the index on load, kept in `index.json.dropped` with the reason it
 * was removed. The record is informational and is not read back by the index.
 */
@Serializable
data class DroppedEntry(
    val songId: String,
    val entry: DownloadEntry,
    val reason: String,
    val droppedAt: Long,
)

/**
 * The stored fields of a track in the download index. The field names are the stored JSON
 * keys and must stay unchanged.
 */
@Serializable
data class IndexedSong(
    val id: Int,
    val title: String,
    val album: String,
    val singer: String,
    val coverUri: String,
    val url: String,
    val spotifyTrackId: String = "",
    val explicit: Boolean = false,
    val durationMs: Int = 0,
)

/** One saved track: the song, the file that holds it, its size and when it was added. */
@Serializable
data class DownloadEntry(
    val song: IndexedSong,
    val path: String,
    val bytes: Long,
    val addedAt: Long,
)

/**
 * Serialized root document of the index. [version] is compared on load; a document from a
 * newer schema version is kept aside unread rather than parsed.
 */
@Serializable
data class IndexFile(
    val version: Int = INDEX_VERSION,
    val entries: Map<String, DownloadEntry> = emptyMap(),
)

/**
 * The download index of one directory. All reads and writes are serialized on an internal
 * lock, and the constructor loads the index from disk. [folders] are further folders of the app
 * whose files belong to the index.
 */
class DownloadIndex(private val directory: File, private val folders: List<File> = emptyList()) {

    private val lock = Any()

    private val entries = LinkedHashMap<String, DownloadEntry>()

    /**
     * A copy of [entries] for the reads, renewed with each change. A read therefore never waits for
     * a save, which holds the lock while it writes the file.
     */
    @Volatile
    private var published: Map<String, DownloadEntry> = emptyMap()

    private val indexFile = File(directory, INDEX_NAME)

    private val tmpFile = File(directory, INDEX_TMP)

    private val droppedFile = File(directory, INDEX_DROPPED)

    /** The message of the last failed save, or null after a successful one. */
    @Volatile
    var lastSaveError: String? = null
        private set

    init {
        load()
    }

    fun get(songId: String): DownloadEntry? = published[songId]

    fun all(): List<DownloadEntry> = published.values.toList()

    fun size(): Int = published.size

    fun totalBytes(): Long = published.values.sumOf { it.bytes }

    fun add(songId: String, entry: DownloadEntry) {
        synchronized(lock) {
            entries[songId] = entry
            persistLocked()
        }
    }

    fun addAll(batch: Map<String, DownloadEntry>) {
        if (batch.isEmpty()) return
        synchronized(lock) {
            entries.putAll(batch)
            persistLocked()
        }
    }

    fun remove(songId: String) {
        synchronized(lock) {
            if (entries.remove(songId) != null) persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            if (entries.isNotEmpty()) {
                entries.clear()
                persistLocked()
            }
        }
    }

    /** Re-reads the index from disk and drops entries whose files are gone or unusable. */
    fun load() {
        read()
        synchronized(lock) { publishLocked() }
    }

    private fun publishLocked() {
        published = LinkedHashMap(entries)
    }

    private fun read() {
        synchronized(lock) {
            entries.clear()
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
            if (!indexFile.exists()) return
            val text = runCatching { indexFile.readBytes().decodeToString() }.getOrNull()
            if (text == null) {
                backupUnreadableIndexLocked()
                return
            }
            val file = runCatching { json.decodeFromString(IndexFile.serializer(), text) }.getOrNull()
            if (file == null || file.version > INDEX_VERSION) {
                backupUnreadableIndexLocked()
                return
            }
            var dropped = false
            for ((songId, entry) in file.entries) {
                val reason = invalidReason(entry)
                if (reason == null) {
                    entries[songId] = entry
                } else {
                    dropped = true
                    retainDroppedLocked(songId, entry, reason)
                }
            }
            if (dropped) persistLocked()
        }
    }

    /**
     * Deletes temporary and partial files in the index directory that no entry refers to.
     * `index.json` and backed-up corrupt indexes are kept.
     */
    fun sweep() {
        synchronized(lock) {
            val referenced = entries.values
                .map { runCatching { File(it.path).canonicalPath }.getOrNull() }
                .filterNotNull()
                .toSet()
            directory.listFiles()?.forEach { file ->
                if (file.isDirectory) return@forEach
                val name = file.name
                if (name == INDEX_NAME) return@forEach
                if (name.endsWith(".corrupt")) return@forEach
                val path = runCatching { file.canonicalPath }.getOrNull() ?: return@forEach
                if (path in referenced) return@forEach
                if (!isDebrisName(name)) return@forEach
                runCatching { file.delete() }
            }
        }
    }

    /**
     * Publishes the changed entries and writes the index, retrying once because a busy file system
     * can reject the first try.
     */
    private fun persistLocked() {
        publishLocked()
        if (!saveOnceLocked()) saveOnceLocked()
    }

    private fun saveOnceLocked(): Boolean {
        val result = runCatching {
            lastSaveError = null
            directory.mkdirs()
            val text = json.encodeToString(
                IndexFile.serializer(),
                IndexFile(INDEX_VERSION, LinkedHashMap(entries)),
            )
            AtomicFiles.writeText(indexFile, text)
            runCatching {
                RandomAccessFile(directory, "r").use { it.fd.sync() }
            }
            true
        }
        result.exceptionOrNull()?.let { lastSaveError = it.message }
        return result.getOrDefault(false)
    }

    /** Keeps an unreadable index as `index.json.corrupt` so it can be inspected later. */
    private fun backupUnreadableIndexLocked() {
        runCatching {
            val corrupt = File(directory, "index.json.corrupt")
            if (corrupt.exists()) corrupt.delete()
            indexFile.renameTo(corrupt)
        }
    }

    /**
     * Returns why an entry cannot be kept, or null when it still points at a non-empty file
     * inside the index directory or a managed download folder.
     */
    private fun invalidReason(entry: DownloadEntry): String? {
        if (entry.path.isBlank()) return "blank path"
        if (entry.bytes <= 0) return "zero recorded bytes"
        // A song in a chosen folder stays in the list while its card is out.
        if (DownloadFolder.isDocument(entry.path)) return null
        val file = File(entry.path)
        if (!file.isFile) return "file missing"
        if (file.length() <= 0) return "file empty"
        if (!isInsideRoot(file)) return "outside managed folders"
        return null
    }

    /**
     * Keeps a dropped entry in `index.json.dropped` (one JSON line per entry, with the reason
     * and the time it was dropped) so that it can be recovered, and logs the drop. Entries are
     * never removed silently.
     */
    private fun retainDroppedLocked(songId: String, entry: DownloadEntry, reason: String) {
        runCatching { android.util.Log.w(LOG_TAG, "download index dropped song $songId: $reason (${entry.path})") }
        runCatching {
            val line = json.encodeToString(
                DroppedEntry.serializer(),
                DroppedEntry(songId, entry, reason, System.currentTimeMillis()),
            )
            directory.mkdirs()
            FileOutputStream(droppedFile, true).use { out ->
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        }
    }

    /** Whether [f] belongs to the app's managed download folders. */
    private fun isInsideRoot(f: File): Boolean {
        if (MusicFolder.validStoredFile(f)) return true
        val path = runCatching { f.canonicalPath }.getOrNull() ?: return false
        return (folders + directory).any { folder ->
            val root = runCatching { folder.canonicalPath }.getOrNull() ?: return@any false
            path == root || path.startsWith(root + File.separator)
        }
    }

    /** Temporary files written by the download engines. */
    private fun isDebrisName(name: String): Boolean =
        name == INDEX_TMP ||
            name.endsWith(".part") ||
            name.endsWith(".flacpart") ||
            name.endsWith(".tmp") ||
            // A song on its way from the playback cache to the downloads.
            name.startsWith("saved-cache-")

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
