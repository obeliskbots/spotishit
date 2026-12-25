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

import com.metrolist.spotify.Spotify
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class SpotifyPlaylist(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
    val images: List<SpotifyImage> = emptyList(),
    val owner: SpotifyPlaylistOwner? = null,
    val tracks: SpotifyPlaylistTracksRef? = null,
    val uri: String? = null,
    val public: Boolean? = null,
    val collaborative: Boolean = false,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    /** The first rows, when the answer that described the playlist held them too. */
    @Transient val firstRows: List<SpotifyPlaylistTrack> = emptyList(),
    /** What the signed-in user may do with it, or null when the answer was not read for a user. */
    @Transient val access: Spotify.PlaylistAccess? = null,
)

/**
 * The owner of a playlist. [image] is the address of the owner's profile picture when the
 * playlist service sends one, or null.
 */
@Serializable
data class SpotifyPlaylistOwner(
    val id: String = "",
    @SerialName("display_name") val displayName: String? = null,
    val uri: String? = null,
    val image: String? = null,
)

/**
 * Lightweight track count reference returned in playlist listings
 */
@Serializable
data class SpotifyPlaylistTracksRef(
    val total: Int = 0,
    val href: String? = null,
)

/**
 * Full playlist track item returned by /playlists/{id}/tracks.
 * [uid] is the playlist-scoped item identifier required by GQL mutations
 * (removeFromPlaylist, moveItemsInPlaylist). It is only populated when
 * tracks are fetched via the GQL fetchPlaylist endpoint.
 */
@Serializable
data class SpotifyPlaylistTrack(
    @SerialName("added_at") val addedAt: String? = null,
    val track: SpotifyTrack? = null,
    @SerialName("is_local") val isLocal: Boolean = false,
    val uid: String? = null,
)
