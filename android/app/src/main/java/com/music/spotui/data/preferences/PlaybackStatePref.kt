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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.TrackRepeat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject

/*
 * The playback session that a fresh app launch restores: the playing track, the queue it
 * came from, the queue position, the source context (for example a playlist) and the
 * shuffle and repeat flags. The session is stored as JSON under `session` in the
 * `PlaybackState` preferences; documents written by older builds kept only a track under
 * `song` and are still read.
 */
private const val PREF = "PlaybackState"
private const val KEY_SONG = "song"
private const val KEY_SESSION = "session"
private const val KEY_POSITION = "positionMs"

private val playbackJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Serialized form of the last playback session. Field names are the stored JSON keys and
 * must stay unchanged.
 */
@Serializable
data class PlaybackSessionRecord(
    val song: SongsModel,
    val queue: List<SongsModel> = emptyList(),
    val songIndex: Int = 0,
    val spotifyContextKind: String? = null,
    val spotifyContextId: String? = null,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    val trackRepeat: TrackRepeat? = null,
)

/** A session read back from storage, with the queue position resolved and the stored position. */
data class RestoredPlaybackSession(
    val song: SongsModel,
    val positionMs: Long,
    val queue: List<SongsModel>,
    val songIndex: Int,
    val spotifyContextKind: String?,
    val spotifyContextId: String?,
    val shuffle: Boolean,
    val trackRepeat: TrackRepeat,
)

/**
 * Saves the session and, when the track changed, resets the stored position through
 * [PlaybackPosition]. A track without a title or url is not stored.
 */
fun saveLastPlayback(
    context: Context,
    song: SongsModel,
    queue: List<SongsModel> = listOf(song),
    songIndex: Int = 0,
    spotifyContextKind: String? = null,
    spotifyContextId: String? = null,
    shuffle: Boolean = false,
    repeat: Boolean = false,
    trackRepeat: TrackRepeat = if (repeat) TrackRepeat.ON else TrackRepeat.OFF,
) {
    if (song.title.isBlank() || song.url.isBlank()) return
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    val previousSongId = loadSessionRecord(preferences)?.song?.id
        ?: runCatching {
            preferences.getString(KEY_SONG, null)?.let { JSONObject(it).optInt("id", -1) }
        }.getOrNull()
        ?: -1
    val storedQueue = queue.ifEmpty { listOf(song) }
    val storedIndex = if (songIndex in 0 until storedQueue.size && storedQueue[songIndex].id == song.id) {
        songIndex
    } else {
        storedQueue.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
    }
    val record = PlaybackSessionRecord(
        song = song,
        queue = storedQueue,
        songIndex = storedIndex,
        spotifyContextKind = spotifyContextKind,
        spotifyContextId = spotifyContextId,
        shuffle = shuffle,
        repeat = repeat,
        trackRepeat = trackRepeat,
    )
    val editor = preferences.edit()
    editor.putString(KEY_SESSION, playbackJson.encodeToString(record))
    if (previousSongId != song.id) PlaybackPosition.reset(editor)
    editor.commit()
}

/** Stores the playback position of the current track; [PlaybackPosition] ignores non-positive values. */
fun saveLastPosition(context: Context, positionMs: Long) {
    PlaybackPosition.save(context, positionMs)
}

/**
 * The stored session, or null when nothing was saved or the stored document is unreadable.
 * A song that is no longer part of its queue is looked up by id; when it is missing the
 * queue position falls back to the first entry.
 */
fun loadLastPlaybackSession(context: Context): RestoredPlaybackSession? {
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    val record = loadSessionRecord(preferences)
    if (record != null) {
        val queue = record.queue.ifEmpty { listOf(record.song) }
        val index = if (record.songIndex in 0 until queue.size && queue[record.songIndex].id == record.song.id) {
            record.songIndex
        } else {
            queue.indexOfFirst { it.id == record.song.id }.takeIf { it >= 0 } ?: 0
        }
        return RestoredPlaybackSession(
            song = record.song,
            positionMs = PlaybackPosition.read(context, preferences),
            queue = queue,
            songIndex = index,
            spotifyContextKind = record.spotifyContextKind,
            spotifyContextId = record.spotifyContextId,
            shuffle = record.shuffle,
            trackRepeat = record.trackRepeat ?: if (record.repeat) TrackRepeat.ON else TrackRepeat.OFF,
        )
    }
    val raw = preferences.getString(KEY_SONG, null) ?: return null
    return runCatching {
        val json = JSONObject(raw)
        val song = SongsModel(
            id = json.optInt("id", -1),
            title = json.optString("title"),
            album = json.optString("album"),
            singer = json.optString("singer"),
            coverUri = json.optString("coverUri"),
            url = json.optString("url"),
            spotifyTrackId = json.optString("spotifyTrackId"),
            explicit = json.optBoolean("explicit", false),
            durationMs = json.optInt("durationMs", 0),
        )
        if (song.title.isBlank() || song.url.isBlank()) {
            null
        } else {
            RestoredPlaybackSession(
                song = song,
                positionMs = PlaybackPosition.read(context, preferences),
                queue = listOf(song),
                songIndex = 0,
                spotifyContextKind = null,
                spotifyContextId = null,
                shuffle = false,
                trackRepeat = TrackRepeat.OFF,
            )
        }
    }.getOrNull()
}

/** The session track and its stored position, or null when there is no session. */
fun loadLastPlayback(context: Context): Pair<SongsModel, Long>? =
    loadLastPlaybackSession(context)?.let { it.song to it.positionMs }

/** Reads the serialized session; null when absent or when the document cannot be decoded. */
private fun loadSessionRecord(preferences: SharedPreferences): PlaybackSessionRecord? {
    val raw = preferences.getString(KEY_SESSION, null) ?: return null
    return runCatching {
        playbackJson.decodeFromString<PlaybackSessionRecord>(raw)
    }.getOrNull()
}
