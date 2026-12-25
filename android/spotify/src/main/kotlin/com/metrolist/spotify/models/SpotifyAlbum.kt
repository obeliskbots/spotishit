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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SpotifyAlbum(
    val id: String = "",
    val name: String = "",
    @SerialName("album_type") val albumType: String? = null,
    val artists: List<SpotifySimpleArtist> = emptyList(),
    val images: List<SpotifyImage> = emptyList(),
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("total_tracks") val totalTracks: Int = 0,
    val tracks: SpotifyPaging<SpotifyTrack>? = null,
    val uri: String? = null,
    val popularity: Int? = null,
    val genres: List<String> = emptyList(),
    /** How exact [releaseDate] is: "day", "month" or "year" (lower case), when the answer says. */
    @SerialName("release_date_precision") val releaseDatePrecision: String? = null,
    /** The record label, when the answer names it. */
    val label: String? = null,
    /** The album's copyright lines, in the order the answer gives them. */
    val copyrights: List<SpotifyCopyright> = emptyList(),
    /** The album's artists with their pictures; filled only by the album request. */
    val artistDetails: List<SpotifyArtist> = emptyList(),
    /** Other releases of the album's first artist; filled only by the album request. */
    val moreByArtist: List<SpotifyAlbum> = emptyList(),
)

/** One copyright line of an album: [type] is "C" for the work and "P" for the sound recording. */
@Serializable
data class SpotifyCopyright(
    val text: String = "",
    val type: String? = null,
)
