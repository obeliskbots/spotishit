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
import com.metrolist.spotify.Spotify.TopContent
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyArtist
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The account's top artists and tracks (GQL: userTopContent). */
internal object TopContentCatalog {
    suspend fun topContent(timeRange: String, artistLimit: Int, trackLimit: Int): TopContent {
        val variables = buildJsonObject {
            put("includeTopArtists", artistLimit > 0)
            put("topArtistsInput", topContentPage(artistLimit, timeRange))
            put("includeTopTracks", trackLimit > 0)
            put("topTracksInput", topContentPage(trackLimit, timeRange))
        }
        val profile = queryData("userTopContent", variables)?.obj("me")?.obj("profile")
            ?: throw SpotifyException(401, "userTopContent returned no profile")
        return TopContent(
            artists = entries(profile.obj("topArtists"), "Artist").mapNotNull(::parseTopArtist),
            tracks = entries(profile.obj("topTracks"), "Track").map { parseGqlTrack(it) }.filter { it.id.isNotBlank() },
        )
    }

    private fun topContentPage(limit: Int, timeRange: String): JsonObject =
        buildJsonObject {
            put("offset", 0)
            put("limit", limit.coerceAtLeast(1))
            put("sortBy", "AFFINITY")
            put("timeRange", timeRange)
        }

    /** What the entries of [page] hold, of those that are of [kind]. */
    private fun entries(page: JsonObject?, kind: String): List<JsonObject> =
        page?.objects("items").orEmpty()
            .mapNotNull { it.obj("data") }
            .filter { it.str("__typename") == kind }

    private fun parseTopArtist(artist: JsonObject): SpotifyArtist? {
        val uri = artist.str("uri") ?: return null
        return SpotifyArtist(
            id = uri.substringAfterLast(":"),
            name = artist.obj("profile")?.str("name") ?: "",
            images = artistImages(artist),
            uri = uri,
        )
    }
}
