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
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus

/*
 * Local record of liked songs. The preference file is named `LikedSongs` and each entry
 * is keyed by the song id, so the liked state survives a restart and is available
 * offline. Every change is published to LikeBus so open screens refresh their buttons.
 */

/** Marks a song as liked. Does nothing when the song is already stored. */
fun addLikedSongId(context: Context, songId: String) {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    if (sharedPreferences.contains(songId)) return
    val editor = sharedPreferences.edit()
    editor.putString(songId, songId)
    editor.apply()
    LikeBus.changed(context, songId, true)
}

/**
 * Marks [songIds] as liked in one preference write and returns the ids that were not stored
 * before. Listeners are not told; the caller publishes the returned ids to [LikeBus] once it no
 * longer holds a lock.
 */
fun addLikedSongIdsQuietly(context: Context, songIds: Collection<String>): List<String> {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    val added = songIds.filter { !sharedPreferences.contains(it) }.distinct()
    if (added.isEmpty()) return added
    val editor = sharedPreferences.edit()
    added.forEach { editor.putString(it, it) }
    editor.apply()
    return added
}

/** Removes the stored like of a song. */
fun removeLikedSongId(context: Context, songId: String) {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    val editor = sharedPreferences.edit()
    editor.remove(songId)
    editor.apply()
    LikeBus.changed(context, songId, false)
}

/** Whether a song is liked, in the account's Liked Songs or, outside the Spotify catalog, on this phone. */
fun isSongLiked(context: Context, songId: String): Boolean {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    return sharedPreferences.contains(songId) || LikedAdditions.holds(context, songId)
}

/** Ids of every liked song. Ids that are not numeric are ignored. */
fun getLikedSongIds(context: Context): Set<Int> {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    return sharedPreferences.all.keys.map { it.toInt() }.toSet()
}

/**
 * The stored likes whose id is not in [keep]. This reads, and on first use loads, the
 * preference file, so callers that hold a lock compute it before taking the lock and pass the
 * result to [removeLikedSongIdsQuietly].
 */
fun staleLikedSongIds(context: Context, keep: Set<String>): List<String> {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    return sharedPreferences.all.keys.filter { it !in keep }
}

/**
 * Removes the stored likes of [songIds] in one preference write. Listeners are not told (see
 * [reconcileLikedSongIds]).
 */
fun removeLikedSongIdsQuietly(context: Context, songIds: Collection<String>) {
    if (songIds.isEmpty()) return
    val editor = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE).edit()
    songIds.forEach { editor.remove(it) }
    editor.apply()
}

/**
 * Chooses the liked state that a like control requests. The target is computed once
 * from the state the control shows and is sent to Spotify unchanged. The local state
 * changes only after Spotify confirms it (see `SpotifySync.setLiked`).
 */
object LikeToggle {

    /** The state to request when a control showing [currentlyLiked] is tapped. */
    fun target(currentlyLiked: Boolean): Boolean = !currentlyLiked
}

/** The subset of [songs] whose id is in [songIds], in the order of [songs]. */
fun getSongsByIds(songIds: Set<Int>, songs: List<SongsModel>): List<SongsModel> {
    return songs.filter { song -> song.id in songIds }
}
