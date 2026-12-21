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
package com.music.spotui.cache

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The title, artist, album and cover of songs whose audio an extension streamed, by Spotify track
 * id. The playback cache stores audio under a track id only, so the Cached list
 * ([com.music.spotui.update.NetworkSavedSongs.findCachedSongs]) reads the details here for songs
 * that are not in Liked Songs or a saved playlist. Kept in one small file with the newest
 * [MAX_SONGS] songs; written on a background thread.
 */
object CachedSongIndex {
    private const val FILE = "cached-songs.json"
    const val MAX_SONGS = 1_000

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CachedSongIndex").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val lock = Any()
    @Volatile private var songs: LinkedHashMap<String, SongsModel>? = null

    /** Records [song] as the newest entry; songs without a Spotify track id are left out. */
    fun record(context: Context, song: SongsModel) {
        val id = song.spotifyTrackId
        if (id.isBlank() || song.title.isBlank()) return
        val app = context.applicationContext
        writer.execute {
            runCatching {
                synchronized(lock) {
                    val map = loaded(app)
                    val known = map[id]
                    if (known == song && map.keys.lastOrNull() == id) return@runCatching
                    map.remove(id)
                    map[id] = song
                    while (map.size > MAX_SONGS) map.remove(map.keys.first())
                    save(app, map.values)
                }
            }
        }
    }

    /** Every recorded song, newest first. */
    fun all(context: Context): List<SongsModel> = synchronized(lock) {
        runCatching { loaded(context.applicationContext).values.reversed() }.getOrDefault(emptyList())
    }

    private fun loaded(context: Context): LinkedHashMap<String, SongsModel> {
        songs?.let { return it }
        val map = LinkedHashMap<String, SongsModel>()
        runCatching {
            val file = File(context.filesDir, FILE)
            if (file.isFile) {
                val array = JSONArray(file.readText())
                for (i in 0 until array.length()) {
                    val song = fromJson(array.getJSONObject(i)) ?: continue
                    map[song.spotifyTrackId] = song
                }
            }
        }
        songs = map
        return map
    }

    private fun save(context: Context, values: Collection<SongsModel>) {
        val array = JSONArray()
        values.forEach { array.put(toJson(it)) }
        val file = File(context.filesDir, FILE)
        val temp = File(context.filesDir, "$FILE.tmp")
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    internal fun toJson(song: SongsModel): JSONObject = JSONObject()
        .put("id", song.id)
        .put("title", song.title)
        .put("album", song.album)
        .put("singer", song.singer)
        .put("cover", song.coverUri)
        .put("url", song.url)
        .put("track", song.spotifyTrackId)
        .put("explicit", song.explicit)
        .put("ms", song.durationMs)

    internal fun fromJson(o: JSONObject): SongsModel? {
        val track = o.optString("track")
        val title = o.optString("title")
        if (track.isBlank() || title.isBlank()) return null
        return SongsModel(
            id = o.optInt("id"),
            title = title,
            album = o.optString("album"),
            singer = o.optString("singer"),
            coverUri = o.optString("cover"),
            url = o.optString("url"),
            spotifyTrackId = track,
            explicit = o.optBoolean("explicit"),
            durationMs = o.optInt("ms"),
        )
    }
}
