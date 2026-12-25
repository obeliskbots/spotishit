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
package com.music.spotui.downloads

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A playlist, or Liked Songs, that the listener asked to keep downloaded. [total] and [saved]
 * are the song counts seen at the last check, [lastAdded] is how many songs that check saved and
 * [lastSync] is its time in epoch milliseconds (0 before the first check).
 */
data class KeptList(
    val kind: String,
    val id: String,
    val name: String,
    val cover: String,
    val since: Long,
    val lastSync: Long = 0L,
    val total: Int = 0,
    val saved: Int = 0,
    val lastAdded: Int = 0,
    val lastError: String? = null,
) {
    /** A key that is unique across kinds. */
    val key: String get() = "$kind:$id"

    /**
     * Whether the last check was less than [pauseMs] ago at [now]. A check that lies ahead of [now]
     * was noted while the device had a wrong date and counts as none.
     */
    fun checkedWithin(pauseMs: Long, now: Long): Boolean = now - lastSync in 0 until pauseMs
}

/**
 * Lists that the listener asked to keep complete somewhere: on the phone ([KeptDownloads]) or in
 * Google Drive ([com.music.spotui.drive.DriveLists]). They are stored in the preference file
 * [file]; [onChange] is told when a list is added or taken out.
 */
open class KeptLists(private val file: String, private val onChange: (Context) -> Unit) {

    private val lock = Any()
    private val version = MutableStateFlow(0)

    /** Changes each time the kept lists or the choices change, for screens that show them. */
    val changes: StateFlow<Int> = version.asStateFlow()

    /** Every kept list, oldest first. */
    fun all(context: Context): List<KeptList> = synchronized(lock) { read(context) }

    fun find(context: Context, kind: String, id: String): KeptList? = all(context).firstOrNull { it.kind == kind && it.id == id }

    fun isKept(context: Context, kind: String, id: String): Boolean = find(context, kind, id) != null

    /** Adds a list, or updates the name and cover of a list that is already kept. */
    fun keep(context: Context, kind: String, id: String, name: String, cover: String) {
        if (id.isBlank()) return
        synchronized(lock) {
            write(context, upsert(read(context), KeptList(kind, id, name, cover, System.currentTimeMillis())))
            setDeclined(context, "$kind:$id", false)
        }
        changed()
        onChange(context)
    }

    /** Stops keeping a list. Songs that were saved stay on the phone. */
    fun forget(context: Context, kind: String, id: String) {
        synchronized(lock) { write(context, read(context).filterNot { it.kind == kind && it.id == id }) }
        changed()
        onChange(context)
    }

    /**
     * Stops keeping a list and remembers that the listener switched "Keep it downloaded" off for
     * it, so the download panel does not offer it switched on again.
     */
    fun decline(context: Context, kind: String, id: String) {
        synchronized(lock) { setDeclined(context, "$kind:$id", true) }
        forget(context, kind, id)
    }

    /** Whether the listener switched "Keep it downloaded" off for this list. */
    fun declined(context: Context, kind: String, id: String): Boolean =
        prefs(context).getStringSet(KEY_DECLINED, emptySet())?.contains("$kind:$id") == true

    private fun setDeclined(context: Context, key: String, on: Boolean) {
        val now = prefs(context).getStringSet(KEY_DECLINED, emptySet()).orEmpty()
        if (on == key in now) return
        prefs(context).edit().putStringSet(KEY_DECLINED, if (on) now + key else now - key).apply()
    }

    /**
     * Pauses or resumes the automatic downloads of a kept list. The listener pauses a list by
     * stopping its download in the download sheet; it stays kept, and its songs are not downloaded
     * on their own again until the listener resumes or restarts that download.
     */
    fun setPaused(context: Context, kind: String, id: String, paused: Boolean) {
        val key = "$kind:$id"
        synchronized(lock) {
            val now = prefs(context).getStringSet(KEY_PAUSED, emptySet()).orEmpty()
            if (paused == key in now) return
            prefs(context).edit().putStringSet(KEY_PAUSED, if (paused) now + key else now - key).apply()
        }
        changed()
    }

    /** Whether the automatic downloads of this kept list are paused (see [setPaused]). */
    fun paused(context: Context, kind: String, id: String): Boolean =
        prefs(context).getStringSet(KEY_PAUSED, emptySet())?.contains("$kind:$id") == true

    /** Stores the outcome of a check of one list. */
    fun record(context: Context, kind: String, id: String, total: Int, saved: Int, added: Int, error: String?) {
        synchronized(lock) {
            write(context, read(context).map {
                if (it.kind != kind || it.id != id) it
                else it.copy(
                    lastSync = System.currentTimeMillis(),
                    total = total,
                    saved = saved,
                    lastAdded = if (error == null) added else it.lastAdded,
                    lastError = error,
                )
            })
        }
        changed()
    }

    /**
     * [lists] with [entry] added at the end, or, when a list with the same kind and id is kept
     * already, with that list's name and cover updated and everything else kept.
     */
    internal fun upsert(lists: List<KeptList>, entry: KeptList): List<KeptList> {
        val existing = lists.firstOrNull { it.key == entry.key } ?: return lists + entry
        val name = entry.name.ifBlank { existing.name }
        val cover = entry.cover.ifBlank { existing.cover }
        return lists.map { if (it.key == entry.key) it.copy(name = name, cover = cover) else it }
    }

    /**
     * The songs of [songs] that are not in [saved] (local song ids), in list order, without
     * repeats or rows that have nothing to download, and at most [limit] of them.
     */
    internal fun missing(songs: List<SongsModel>, saved: Set<Int>, limit: Int): List<SongsModel> {
        if (limit <= 0) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<SongsModel>()
        for (song in songs) {
            if (song.url.isBlank() || song.id in saved || !seen.add(song.url)) continue
            out += song
            if (out.size >= limit) break
        }
        return out
    }

    internal fun encode(lists: List<KeptList>): String = JSONArray().apply {
        for (list in lists) {
            put(
                JSONObject()
                    .put("kind", list.kind)
                    .put("id", list.id)
                    .put("name", list.name)
                    .put("cover", list.cover)
                    .put("since", list.since)
                    .put("sync", list.lastSync)
                    .put("total", list.total)
                    .put("saved", list.saved)
                    .put("added", list.lastAdded)
                    .apply { list.lastError?.let { put("error", it) } },
            )
        }
    }.toString()

    internal fun decode(raw: String?): List<KeptList> {
        val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        val out = ArrayList<KeptList>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val kind = item.optString("kind")
            val id = item.optString("id")
            if (kind != KeptDownloads.PLAYLIST && kind != KeptDownloads.LIKED || id.isBlank()) continue
            if (out.any { it.kind == kind && it.id == id }) continue
            out += KeptList(
                kind = kind,
                id = id,
                name = item.optString("name"),
                cover = item.optString("cover"),
                since = item.optLong("since"),
                lastSync = item.optLong("sync"),
                total = item.optInt("total"),
                saved = item.optInt("saved"),
                lastAdded = item.optInt("added"),
                lastError = item.optString("error").ifBlank { null },
            )
        }
        return out
    }

    /** Tells screens that show the kept lists to read them again. */
    internal fun changed() {
        version.value = version.value + 1
    }

    protected fun prefs(context: Context) = context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE)

    private fun read(context: Context): List<KeptList> = decode(prefs(context).getString(KEY_LISTS, null))

    private fun write(context: Context, lists: List<KeptList>) {
        val editor = prefs(context).edit()
        if (lists.isEmpty()) editor.remove(KEY_LISTS) else editor.putString(KEY_LISTS, encode(lists))
        editor.apply()
    }

    private companion object {
        const val KEY_LISTS = "lists"
        const val KEY_DECLINED = "declined"
        const val KEY_PAUSED = "paused"
    }
}
