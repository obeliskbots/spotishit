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

package com.metrolist.spotify

import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

// Reads the pictures, artists and tracks that the answers of many catalog queries contain.

private fun parseGqlImage(source: JsonObject): SpotifyImage? {
    val url = source.str("url") ?: return null
    return SpotifyImage(url = url, height = source.int("height"), width = source.int("width"))
}

internal fun parseGqlImages(sources: JsonArray?): List<SpotifyImage> =
    sources.orEmpty().filterIsInstance<JsonObject>().mapNotNull(::parseGqlImage)

/** The cover pictures of an album, a show or an episode. */
internal fun coverImages(holder: JsonObject?): List<SpotifyImage> = parseGqlImages(holder?.obj("coverArt")?.arr("sources"))

/** The profile pictures of an artist. */
internal fun artistImages(artist: JsonObject?): List<SpotifyImage> =
    parseGqlImages(artist?.obj("visuals")?.obj("avatarImage")?.arr("sources"))

/** The pictures of a playlist, which come in groups of sizes (`images.items[].sources[]`). */
internal fun parseGqlPlaylistImages(imagesObj: JsonObject?): List<SpotifyImage> =
    imagesObj?.objects("items").orEmpty().flatMap { imageGroup -> parseGqlImages(imageGroup.arr("sources")) }

internal fun parseGqlSimpleArtist(artistObj: JsonObject): SpotifySimpleArtist? {
    val uri = artistObj.str("uri") ?: return null
    return SpotifySimpleArtist(
        id = uri.substringAfterLast(":"),
        name = artistObj.obj("profile")?.str("name") ?: "",
        uri = uri,
    )
}

/** An artist with a picture, as lists of artists name them. Null without an address or a name. */
internal fun parseGqlArtist(artist: JsonObject): SpotifyArtist? {
    val uri = artist.str("uri") ?: return null
    return SpotifyArtist(
        id = uri.substringAfterLast(":"),
        name = artist.obj("profile")?.str("name") ?: return null,
        images = artistImages(artist),
        uri = uri,
    )
}

/** The artists of a track, an album or a release. Entries without an address are left out. */
internal fun simpleArtists(holder: JsonObject?): List<SpotifySimpleArtist> =
    holder?.obj("artists")?.objects("items").orEmpty().mapNotNull(::parseGqlSimpleArtist)

/**
 * Parses the common track data structure shared across multiple GQL
 * operations (fetchPlaylist, fetchLibraryTracks, queryArtistOverview, etc.).
 *
 * @param albumOverride When non-null, used instead of the `albumOfTrack`
 *   field (needed for album-track responses where no albumOfTrack is present).
 * @param uriOverride When non-null, used as the track URI instead of
 *   reading it from [trackData]. Needed when the URI lives on a wrapper
 *   object (e.g. `track._uri`) rather than inside `track.data`.
 */
internal fun parseGqlTrack(
    trackData: JsonObject,
    albumOverride: SpotifySimpleAlbum? = null,
    uriOverride: String? = null,
): SpotifyTrack {
    val uri = uriOverride
        ?: trackData.str("uri")
        ?: trackData.str("_uri")
        ?: ""
    SpotifyLocalFile.of(uri)?.let { return localTrack(uri, it) }
    val trackId = uri.substringAfterLast(":")

    val artists = simpleArtists(trackData)
    val album =
        albumOverride ?: run {
            val albumData = trackData.obj("albumOfTrack")
            val albumUri = albumData?.str("uri") ?: ""
            val albumId = albumUri.substringAfterLast(":")
            SpotifySimpleAlbum(
                id = albumId,
                name = albumData?.str("name") ?: "",
                images = coverImages(albumData),
                uri = albumUri.ifEmpty { null },
            )
        }

    return SpotifyTrack(
        id = trackId,
        name = trackData.str("name") ?: "",
        artists = artists,
        album = album,
        durationMs = parseGqlTrackDurationMs(trackData),
        explicit = trackData.obj("contentRating")?.str("label") == "EXPLICIT",
        uri = uri.ifEmpty { null },
        isPlayable = trackData.obj("playability")?.bool("playable"),
        // Album track lists (getAlbum) carry the position of each track on its release.
        trackNumber = trackData.int("trackNumber")?.takeIf { it > 0 },
        discNumber = trackData.int("discNumber")?.takeIf { it > 0 },
    )
}

/** The row of a local [file]. It has no id, and the catalog cannot play it. */
private fun localTrack(uri: String, file: SpotifyLocalFile) =
    SpotifyTrack(
        name = file.title,
        artists = listOf(SpotifySimpleArtist(name = file.artist)).filter { it.name.isNotEmpty() },
        album = SpotifySimpleAlbum(name = file.album),
        durationMs = file.durationMs,
        isLocal = true,
        uri = uri,
        isPlayable = false,
    )

/**
 * Extracts track duration in ms from GQL track payload.
 * Tries multiple keys because different operations may return duration
 * as nested (trackDuration.totalMilliseconds or duration.totalMilliseconds)
 * or flat (durationMs / duration_ms).
 */
private fun parseGqlTrackDurationMs(trackData: JsonObject): Int {
    trackData.obj("trackDuration")?.int("totalMilliseconds")?.let { if (it > 0) return it }
    trackData.obj("duration")?.int("totalMilliseconds")?.let { if (it > 0) return it }
    trackData.int("durationMs")?.let { if (it > 0) return it }
    trackData.int("duration_ms")?.let { if (it > 0) return it }
    // Some APIs return duration in seconds
    trackData.int("duration")?.let { sec -> if (sec > 0) return sec * 1000 }
    return 0
}
