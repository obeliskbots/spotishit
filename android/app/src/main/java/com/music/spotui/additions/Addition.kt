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

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import org.json.JSONArray
import org.json.JSONObject

/**
 * One song the listener added on this phone to a playlist of somebody else. [replaces] is the
 * track id of the row whose place the song takes, or empty for a song at the end.
 */
data class Addition(val song: SongsModel, val replaces: String = "") {
    /** What names the song among the rows of a playlist; see [additionKey]. */
    val key: String get() = song.additionKey

    internal fun toJson(): JSONObject = JSONObject().apply {
        if (song.spotifyTrackId.isNotBlank()) put("track", song.spotifyTrackId) else put("address", song.url)
        put("title", song.title)
        put("artist", song.singer)
        if (song.album.isNotBlank()) put("album", song.album)
        if (song.coverUri.isNotBlank()) put("cover", song.coverUri)
        if (song.explicit) put("explicit", true)
        if (song.durationMs > 0) put("ms", song.durationMs)
        song.addedAt?.let { put("at", it) }
        if (replaces.isNotBlank()) put("replaces", replaces)
    }

    internal companion object {
        /** The addition stored as [json], or null when it names no song. */
        fun fromJson(json: JSONObject): Addition? {
            val track = json.optString("track")
            val address = json.optString("address")
            val title = json.optString("title")
            if (title.isBlank() || (track.isBlank() && address.isBlank())) return null
            val song = songRow(
                track = track,
                address = address,
                title = title,
                artist = json.optString("artist"),
                album = json.optString("album"),
                cover = json.optString("cover"),
                explicit = json.optBoolean("explicit"),
                durationMs = json.optInt("ms"),
                addedAt = json.optLong("at").takeIf { it > 0L },
            )
            return Addition(song, json.optString("replaces"))
        }
    }
}

/** The track id of a catalog song, the queue address of a song from another engine. */
val SongsModel.additionKey: String get() = spotifyTrackId.ifBlank { url }

/**
 * A playlist row for a catalog song ([track]) or for a song of another engine ([address]). The id
 * and the queue address follow from the two, so the same song is the same row everywhere.
 */
internal fun songRow(
    track: String,
    address: String,
    title: String,
    artist: String,
    album: String,
    cover: String,
    explicit: Boolean,
    durationMs: Int,
    addedAt: Long?,
): SongsModel = SongsModel(
    id = (if (track.isNotBlank()) "track:$track" else address).hashCode() and 0x7fffffff,
    title = title,
    album = album,
    singer = artist,
    coverUri = cover,
    url = if (track.isNotBlank()) SongPlayer.buildSpotifyPlayQuery(track, title, artist) else address,
    spotifyTrackId = track,
    explicit = explicit,
    durationMs = durationMs,
    addedAt = addedAt,
)

/** The additions of every playlist as they are stored, and read back. */
internal object AdditionsJson {
    fun write(all: Map<String, List<Addition>>): JSONObject = JSONObject().put(
        "playlists",
        JSONObject().apply {
            for ((playlistId, additions) in all) {
                put(playlistId, JSONArray().apply { additions.forEach { put(it.toJson()) } })
            }
        },
    )

    fun read(json: JSONObject): Map<String, List<Addition>> {
        val playlists = json.optJSONObject("playlists") ?: return emptyMap()
        return buildMap {
            for (playlistId in playlists.keys()) {
                val rows = playlists.optJSONArray(playlistId) ?: continue
                val additions = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(Addition::fromJson) }
                    .distinctBy { it.key }
                if (additions.isNotEmpty()) put(playlistId, additions)
            }
        }
    }
}
