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
 * An album, single, compilation or playlist card. The optional trailing fields hold
 * playlist details; cached entries written before they existed decode with their defaults.
 */
@Serializable
data class AlbumsModel @JvmOverloads constructor(
    val id: Int,
    val artists: String,
    val coverUri: String,
    val name: String,
    val time: String,
    // Release kind from Spotify: "album", "single", "compilation"... Empty when unknown.
    val type: String = "",
    // Profile image URL of the playlist owner. Empty when unknown.
    val ownerImageUri: String = "",
    // Number of tracks reported by the provider. 0 when unknown.
    val trackCount: Int = 0,
    // Whether the playlist accepts edits from other users.
    val collaborative: Boolean = false,
    // Playlist description as HTML from the provider. Empty when unknown.
    val descriptionHtml: String = "",
    // Catalog id of an album. Empty for playlists and when unknown.
    val spotifyId: String = "",
    // What the listener may change on a playlist, as the name of a PlaylistRole. Empty when unknown.
    val role: String = "",
) {
    constructor() : this(-1, "", "", "", "")
}
