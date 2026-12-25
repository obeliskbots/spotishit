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

import android.content.Context
import android.content.SharedPreferences
import android.util.JsonWriter
import android.util.Log
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.ChangeList
import com.music.spotui.threads.Workers
import java.io.File
import java.io.OutputStream
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local listening history: one entry per playback start, newest first, capped.
 * Backs the History & stats screen; individual entries can be deleted and the
 * whole log cleared.
 */
data class HistoryEntry(
    val ts: Long,
    val songId: Int,
    val title: String,
    val singer: String,
    val album: String = "",
    val image: String = "",
    /** What the player was given, empty in entries of versions that did not keep it. */
    val url: String = "",
    val trackId: String = "",
)

private const val PREF = "ListeningHistory"
private const val KEY = "entries"
private const val FILE_NAME = "listening-history.json"
private const val MAX_ENTRIES = 500
private const val TAG = "ListeningHistory"

private fun List<HistoryEntry>.writeJson(target: OutputStream) {
    val json = JsonWriter(target.bufferedWriter())
    json.beginArray()
    for (entry in this) json.entry(entry)
    json.endArray().flush()
}

private fun JsonWriter.entry(entry: HistoryEntry) {
    beginObject()
        .name("ts").value(entry.ts).name("songId").value(entry.songId).name("title").value(entry.title)
        .name("singer").value(entry.singer).name("album").value(entry.album).name("image").value(entry.image)
    if (entry.url.isNotEmpty()) name("url").value(entry.url)
    if (entry.trackId.isNotEmpty()) name("trackId").value(entry.trackId)
    endObject()
}

private fun HistoryEntry.toJson(): String = StringWriter().also { JsonWriter(it).entry(this) }.toString()

private fun JSONObject.toEntry() = HistoryEntry(
    ts = optLong("ts"), songId = optInt("songId", -1), title = optString("title"),
    singer = optString("singer"), album = optString("album"), image = optString("image"),
    url = optString("url"), trackId = optString("trackId"),
)

/**
 * The stored history. It is read once and kept in memory, and each change is written to [file] on a
 * background thread, so a new song costs the main thread no parsing and no writing. A new song is
 * added to the [ChangeList] of the file, so that the other entries are not written again with it.
 *
 * Earlier versions kept the entries in the preferences [earlier]. They are read from there until
 * the file exists, and removed only after the file has been written.
 */
internal class ListeningHistoryStore(val file: File, private val earlier: SharedPreferences) {
    private val changes = ChangeList(file)

    @Volatile
    var entries: List<HistoryEntry> = read()
        private set

    private val saveQueued = AtomicBoolean(false)

    /** New entries that are not stored yet, oldest first, and whether another change needs the whole file written. */
    private val added = ArrayList<HistoryEntry>()
    private var rewrite = false

    /** Replaces the entries with what [edit] makes of them; the same list means that nothing changed. */
    @Synchronized
    fun change(edit: (List<HistoryEntry>) -> List<HistoryEntry>) {
        val next = edit(entries)
        if (next === entries) return
        entries = next
        rewrite = true
        queueSave()
    }

    /** Puts [entry] before the others. The same song twice in a row, as after a pause or a seek, is one entry. */
    @Synchronized
    fun add(entry: HistoryEntry) {
        if (entries.firstOrNull()?.songId == entry.songId) return
        entries = (listOf(entry) + entries).take(MAX_ENTRIES)
        added += entry
        queueSave()
    }

    /** Has [file] hold every entry by itself, for whoever copies it. Blocking. */
    fun writeWhole() = writer.submit {
        if (!changes.isNotEmpty() && !synchronized(this) { rewrite || added.isNotEmpty() }) return@submit
        synchronized(this) { rewrite = true }
        save()
    }.get()

    private fun queueSave() {
        if (saveQueued.compareAndSet(false, true)) writer.execute(::save)
    }

    private fun read(): List<HistoryEntry> {
        val stored = runCatching {
            val text = if (file.isFile) file.readBytes().decodeToString() else earlier.getString(KEY, null) ?: return emptyList()
            val array = JSONArray(text)
            List(array.length()) { array.getJSONObject(it).toEntry() }
        }.onFailure { Log.w(TAG, "Could not read the history", it) }.getOrDefault(emptyList())
        val since = changes.read().mapNotNull { runCatching { JSONObject(it).toEntry() }.getOrNull() }
        return if (since.isEmpty()) stored else (since.asReversed() + stored).take(MAX_ENTRIES)
    }

    private fun save() {
        saveQueued.set(false)
        val all: List<HistoryEntry>
        val new: List<HistoryEntry>
        val whole: Boolean
        synchronized(this) {
            all = entries
            new = added.toList()
            whole = rewrite
            added.clear()
            rewrite = false
        }
        if (!whole && (new.isEmpty() || changes.add(new.map { it.toJson() }))) return
        runCatching {
            AtomicFiles.write(file) { all.writeJson(it) }
            changes.clear()
            if (earlier.contains(KEY)) earlier.edit().remove(KEY).apply()
        }.onFailure {
            synchronized(this) { rewrite = true }
            Log.w(TAG, "Could not write the history", it)
        }
    }

    internal companion object {
        /** One thread for all writes, so they reach the file in order. */
        val writer = Workers.single("spotishit-listening-history", Thread.MIN_PRIORITY)
    }
}

private var openStore: ListeningHistoryStore? = null

/** The history of the app, opened when it is first asked for. */
@Synchronized
internal fun listeningHistoryStore(context: Context): ListeningHistoryStore {
    val file = File(context.filesDir, FILE_NAME)
    return openStore?.takeIf { it.file == file }
        ?: ListeningHistoryStore(file, context.getSharedPreferences(PREF, Context.MODE_PRIVATE)).also { openStore = it }
}

fun getListeningHistory(context: Context): List<HistoryEntry> = listeningHistoryStore(context).entries

fun addListeningHistory(context: Context, entry: HistoryEntry) {
    if (entry.title.isBlank()) return
    listeningHistoryStore(context).add(entry)
}

fun removeListeningHistory(context: Context, entry: HistoryEntry) =
    listeningHistoryStore(context).change { entries -> entries.filterNot { it.ts == entry.ts && it.songId == entry.songId } }

fun clearListeningHistory(context: Context) = listeningHistoryStore(context).change { emptyList() }
