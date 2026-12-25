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

package com.music.spotui.data.entity

import kotlinx.serialization.Serializable

/**
 * A single row in "Your Library": either a saved album or a saved or followed playlist.
 * [spotifyId] is the Spotify string id used to open the detail screen (playlistRoute for
 * playlists, name-based albumRoute for albums). [artists] are the names of an album's artists in one
 * text; its first artist is kept by itself as well, because a name may hold a comma. Rows stored
 * by an earlier version have no first artist.
 */
@Serializable
data class LibraryEntry @JvmOverloads constructor(
    val spotifyId: String,
    val name: String,
    val subtitle: String,
    val coverUri: String,
    val isPlaylist: Boolean,
    val artists: String = "",
    val firstArtist: String = "",
    val firstArtistId: String = "",
)
