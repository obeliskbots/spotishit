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

import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyCopyright
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifySimpleAlbum
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An album's page (GQL: getAlbum): the album with its tracks and what the page shows below them. */
internal object AlbumCatalog {
    /** How many songs of an album one answer holds at most. */
    private const val PAGE = 50

    /** An album with all its songs. */
    suspend fun album(albumId: String): SpotifyAlbum {
        val album = albumPage(albumId, 0)
        val simple = SpotifySimpleAlbum(
            id = albumId,
            name = album.str("name") ?: "",
            artists = simpleArtists(album),
            images = coverImages(album),
            releaseDate = album.obj("date")?.str("isoString"),
            albumType = album.str("type")?.lowercase(),
            uri = "spotify:album:$albumId",
        )
        val trackPage = album.obj("tracksV2")
        val totalTracks = trackPage?.int("totalCount") ?: 0
        val firstRows = trackPage?.objects("items").orEmpty()
        // An unknown release has neither a name nor songs. One that is named and comes without its
        // songs is only part of an answer, and is not taken for a release that left the catalog.
        if (firstRows.isEmpty() && simple.name.isNotEmpty() && (totalTracks > 0 || trackPage?.int("totalCount") == null)) {
            throw SpotifyException(503, "getAlbum answered without the songs")
        }
        val rows = firstRows + rowsAfterTheFirstPage(albumId, totalTracks)
        val tracks = rows.mapNotNull { row ->
            row.obj("track")?.let { parseGqlTrack(it, albumOverride = simple) }
        }
        return SpotifyAlbum(
            id = albumId,
            name = simple.name,
            albumType = simple.albumType,
            artists = simple.artists,
            images = simple.images,
            releaseDate = simple.releaseDate,
            totalTracks = totalTracks,
            tracks = SpotifyPaging(items = tracks, total = totalTracks),
            uri = simple.uri,
            releaseDatePrecision = album.obj("date")?.str("precision")?.lowercase(),
            label = album.str("label")?.trim()?.takeIf { it.isNotEmpty() },
            copyrights = album.obj("copyright")?.objects("items").orEmpty().mapNotNull(::parseCopyright),
            artistDetails = album.obj("artists")?.objects("items").orEmpty().mapNotNull(::parseGqlArtist),
            moreByArtist = album.obj("moreAlbumsByArtist")?.objects("items")?.firstOrNull()
                ?.obj("discography")?.obj("popularReleasesAlbums")?.objects("items").orEmpty()
                .mapNotNull(::parseOtherAlbum)
                .filter { it.id != albumId },
        )
    }

    /** One answer about an album: its details and the songs from [offset] on. */
    private suspend fun albumPage(albumId: String, offset: Int): JsonObject {
        val variables = buildJsonObject {
            put("uri", "spotify:album:$albumId")
            put("locale", "")
            put("offset", offset)
            put("limit", PAGE)
        }
        return queryData("getAlbum", variables, allowPublicToken = true)?.obj("albumUnion")
            ?: throw invalidAnswer("getAlbum")
    }

    /** The remaining pages are asked for side by side. When one fails, the whole album does. */
    private suspend fun rowsAfterTheFirstPage(albumId: String, totalTracks: Int): List<JsonObject> = coroutineScope {
        (PAGE until totalTracks step PAGE)
            .map { offset -> async { albumPage(albumId, offset).obj("tracksV2")?.objects("items").orEmpty() } }
            .awaitAll().flatten()
    }

    private fun parseCopyright(line: JsonObject): SpotifyCopyright? {
        val text = line.str("text")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return SpotifyCopyright(text = text, type = line.str("type"))
    }

    /** An album listed under "More by" the artist of the page. */
    private fun parseOtherAlbum(album: JsonObject): SpotifyAlbum? {
        val id = album.str("uri")?.substringAfterLast(":") ?: return null
        return SpotifyAlbum(
            id = id,
            name = album.str("name") ?: return null,
            albumType = album.str("type")?.lowercase(),
            images = coverImages(album),
            releaseDate = album.obj("date")?.int("year")?.toString(),
            uri = "spotify:album:$id",
        )
    }
}
