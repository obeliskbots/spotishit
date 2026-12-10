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

package com.music.spotui.di

/**
 * The Spotify context a playback queue was started from, such as a playlist or Liked Songs.
 *
 * [kind] is the context type reported by the player (`playlist` or `collection`). [id] is the
 * identifier for that context. Use [isSupported] to check whether the pair can be reproduced by
 * the Spotify web player.
 */
data class SpotifyPlaybackContext(
    val kind: String,
    val id: String,
) {

    /**
     * True for a playlist with a 22-character base-62 identifier, and for the Liked Songs
     * collection (`collection` / `tracks`). Any other pair is not supported.
     */
    fun isSupported(): Boolean {
        if (kind == "playlist" && PLAYLIST_ID.matches(id)) return true
        return kind == "collection" && id == "tracks"
    }

    companion object {
        private val PLAYLIST_ID = Regex("[A-Za-z0-9]{22}")

        /**
         * Returns a context for the given pair, or null when either value is null or the pair is
         * not [isSupported].
         */
        fun from(kind: String?, id: String?): SpotifyPlaybackContext? {
            if (kind != null && id != null) {
                val context = SpotifyPlaybackContext(kind, id)
                if (context.isSupported()) return context
            }
            return null
        }

        /** Returns a playlist context for [id], or null when the identifier is not a valid playlist id. */
        fun playlist(id: String): SpotifyPlaybackContext? {
            val context = SpotifyPlaybackContext("playlist", id)
            return if (context.isSupported()) context else null
        }

        /** Returns the context for the user's Liked Songs collection. */
        fun likedSongs(): SpotifyPlaybackContext = SpotifyPlaybackContext("collection", "tracks")
    }
}
