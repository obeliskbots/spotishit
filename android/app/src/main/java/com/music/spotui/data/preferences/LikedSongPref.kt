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

/** Removes the stored like of a song. */
fun removeLikedSongId(context: Context, songId: String) {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    val editor = sharedPreferences.edit()
    editor.remove(songId)
    editor.apply()
    LikeBus.changed(context, songId, false)
}

fun isSongLiked(context: Context, songId: String): Boolean {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    return sharedPreferences.contains(songId)
}

/** Ids of every liked song. Ids that are not numeric are ignored. */
fun getLikedSongIds(context: Context): Set<Int> {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    return sharedPreferences.all.keys.map { it.toInt() }.toSet()
}

/**
 * Removes every stored like whose id is not in [keep]. Used after a complete
 * library fetch so that songs removed on Spotify leave the local record too.
 * This does not notify [LikeBus]; the caller refreshes the screens it needs.
 */
fun reconcileLikedSongIds(context: Context, keep: Set<String>) {
    val sharedPreferences = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
    val stale = sharedPreferences.all.keys.filter { it !in keep }
    if (stale.isEmpty()) return
    val editor = sharedPreferences.edit()
    stale.forEach { editor.remove(it) }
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

    /** The notice shown once a like change has been confirmed and applied. */
    fun message(target: Boolean): String =
        if (target) "Added to Liked Songs" else "Removed from Liked Songs"
}

/** The subset of [songs] whose id is in [songIds], in the order of [songs]. */
fun getSongsByIds(songIds: Set<Int>, songs: List<SongsModel>): List<SongsModel> {
    return songs.filter { song -> song.id in songIds }
}
