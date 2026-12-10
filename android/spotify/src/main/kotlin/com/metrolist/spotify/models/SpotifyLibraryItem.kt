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

package com.metrolist.spotify.models

import kotlinx.serialization.Serializable

/**
 * A node in the user's Spotify library tree as exposed by the libraryV3 GraphQL
 * operation. The user can organize playlists into folders and nest folders inside
 * folders; libraryV3 returns each level as a list of [SpotifyLibraryItem] entries.
 *
 * The library API exposes both the flat list of playlists ([SpotifyPlaylist]) used
 * for places that don't care about hierarchy (Android Auto, picker dialogs, search)
 * and this hierarchical view used by the library UI to faithfully render the user's
 * folder organization.
 */
@Serializable
sealed class SpotifyLibraryItem {
    abstract val uri: String

    @Serializable
    data class Playlist(
        val playlist: SpotifyPlaylist,
    ) : SpotifyLibraryItem() {
        override val uri: String get() = playlist.uri ?: "spotify:playlist:${playlist.id}"
    }

    @Serializable
    data class Folder(
        val folder: SpotifyLibraryFolder,
    ) : SpotifyLibraryItem() {
        override val uri: String get() = folder.uri
    }
}

/**
 * A user-created folder in the Spotify library. Folders are containers only —
 * they have a name and a child count, but no playable content of their own. To
 * load the children pass the folder's [uri] back into the library API.
 */
@Serializable
data class SpotifyLibraryFolder(
    val uri: String,
    val name: String,
    val totalChildren: Int = 0,
)
