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

package com.music.spotui.additions

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * Songs the listener added to playlists of others, and songs of other engines in playlists of
 * their own. The playlist itself is never changed: the songs are kept in one file on this phone
 * and joined with the playlist's rows wherever the playlist is listed or played ([AdditionRows]).
 *
 * The file is read once, on the first [load]; without a file nothing is held and nothing is done.
 */
object Additions {
    private const val TAG = "SpotishitAdditions"
    private const val FILE = "playlist-additions.json"

    private val held = MutableStateFlow<Map<String, List<Addition>>>(emptyMap())

    /** The additions by playlist id. Empty until [load] has run. */
    val all: StateFlow<Map<String, List<Addition>>> = held.asStateFlow()

    @Volatile
    private var loaded = false

    /** Writes the file one change at a time, in the order the changes were made. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Reads the stored additions when they have not been read yet. Blocking. */
    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            // After a write that was cut off only the backup may be there, which AtomicFile finds itself.
            runCatching { held.value = AdditionsJson.read(JSONObject(file(context).readFully().toString(Charsets.UTF_8))) }
                .onFailure { if (it !is FileNotFoundException) Log.w(TAG, "reading failed: ${it.message}") }
            loaded = true
        }
    }

    /** The additions of [playlistId], oldest first. */
    fun of(playlistId: String): List<Addition> = held.value[playlistId].orEmpty()

    /** How many songs the additions add to [playlistId]; see [AdditionRows.extra]. */
    fun extra(playlistId: String): Int =
        of(playlistId).let { if (it.isEmpty()) 0 else AdditionRows.extra(HomeCache.playlistSongs[playlistId], it) }

    /** Adds [songs] to [playlistId]; see [AdditionRows.with]. */
    fun add(context: Context, playlistId: String, songs: List<Addition>) =
        change(context) { all -> all + (playlistId to AdditionRows.with(all[playlistId].orEmpty(), songs)) }

    /** Gives the song [key] of [playlistId] the [cover] that was kept for it after it had been added. */
    fun cover(context: Context, playlistId: String, key: String, cover: String) {
        change(context) { all ->
            val songs = all[playlistId] ?: return@change all
            all + (playlistId to songs.map { if (it.key == key) it.copy(song = it.song.copy(coverUri = cover)) else it })
        }
        // The song may have been taken out again in the meantime.
        if (cover !in covers(held.value)) EngineCovers.drop(context, setOf(cover))
    }

    /** Takes the songs named by [keys] out of [playlistId]. */
    fun remove(context: Context, playlistId: String, keys: Set<String>) = change(context) { all ->
        val left = all[playlistId].orEmpty().filterNot { it.key in keys }
        if (left.isEmpty()) all - playlistId else all + (playlistId to left)
    }

    /** True when [songs], started from [playlistId], hold a song that Spotify does not know there. */
    fun touches(playlistId: String, songs: List<SongsModel>): Boolean {
        val additions = of(playlistId).ifEmpty { return false }
        val keys = AdditionRows.keysOutside(HomeCache.playlistSongs[playlistId].orEmpty(), additions)
        return songs.any { it.additionKey in keys }
    }

    /**
     * The songs of [playlistId] as [rows] report them, joined with the additions. The songs at
     * the end are added once the list is complete, or when the flow ends without completing it.
     */
    fun joined(context: Context, playlistId: String, rows: Flow<Response<List<SongsModel>>>): Flow<Response<List<SongsModel>>> =
        flow {
            load(context)
            var last: List<SongsModel>? = null
            var whole = false
            rows.collect { response ->
                if (response is Response.Success) {
                    last = response.data
                    whole = HomeCache.isComplete("playlist:$playlistId", response.data)
                    emit(Response.Success(AdditionRows.join(response.data, of(playlistId), whole)))
                } else {
                    emit(response)
                }
            }
            val listed = last ?: return@flow
            val additions = of(playlistId)
            if (!whole && additions.isNotEmpty()) emit(Response.Success(AdditionRows.join(listed, additions, whole = true)))
        }

    /** Everything that is stored, for a backup. A cover kept only on this phone is left out. */
    fun collect(context: Context): JSONObject {
        load(context)
        return AdditionsJson.write(
            held.value.mapValues { (_, additions) ->
                additions.map { if (onlyHere(it.song.coverUri)) it.copy(song = it.song.copy(coverUri = "")) else it }
            },
        )
    }

    /** Whether [cover] is a file of this phone or a picture of its music library, whose address means another one elsewhere. */
    private fun onlyHere(cover: String): Boolean = cover.startsWith("/") || cover.startsWith("content://")

    /** Adds the songs of a backup made by [collect] to those stored on this phone. */
    fun apply(context: Context, saved: JSONObject) {
        val restored = AdditionsJson.read(saved)
        if (restored.isEmpty()) return
        change(context) { all ->
            all + restored.mapValues { (playlistId, additions) ->
                val present = all[playlistId].orEmpty()
                val taken = present.mapNotNullTo(HashSet()) { it.replaces.ifEmpty { null } }
                AdditionRows.with(present, additions.filterNot { it.replaces in taken })
            }
        }
    }

    private fun change(context: Context, edit: (Map<String, List<Addition>>) -> Map<String, List<Addition>>) {
        load(context)
        synchronized(this) {
            val before = held.value
            val next = edit(before)
            if (next == before) return
            held.value = next
            val target = file(context)
            val unused = covers(before) - covers(next)
            writes.launch {
                store(target, next)
                EngineCovers.drop(context, unused)
            }
        }
    }

    private fun covers(all: Map<String, List<Addition>>): Set<String> =
        all.values.flatMapTo(HashSet()) { additions -> additions.map { it.song.coverUri } }

    private fun store(file: AtomicFile, all: Map<String, List<Addition>>) {
        runCatching {
            if (all.isEmpty()) return file.delete()
            val stream = file.startWrite()
            try {
                stream.write(AdditionsJson.write(all).toString().toByteArray())
                file.finishWrite(stream)
            } catch (error: Throwable) {
                file.failWrite(stream)
                throw error
            }
        }.onFailure { Log.w(TAG, "storing failed: ${it.message}") }
    }

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE))

    /** Waits for the writes that were started and forgets what was read. */
    internal suspend fun resetForTest() {
        writes.launch { }.join()
        synchronized(this) {
            held.value = emptyMap()
            loaded = false
        }
    }
}
