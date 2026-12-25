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

import com.metrolist.spotify.SpotifyRequests.graphqlPost
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyPaging
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The "What's New" feed: new music and episodes of what the account follows (GQL: queryWhatsNewFeed). */
internal object WhatsNewCatalog {
    suspend fun newReleases(limit: Int, offset: Int): NewReleasesResponse {
        val feed = feedIn(ask("ALBUM", limit, offset))
        val paging = feed.obj("pagingInfo")
        return NewReleasesResponse(
            albums = SpotifyPaging(
                items = feed.objects("items").mapNotNull(::parseNewAlbum),
                total = feed.int("totalCount") ?: 0,
                limit = paging?.int("limit") ?: limit,
                offset = paging?.int("offset") ?: offset,
            ),
        )
    }

    suspend fun newEpisodes(limit: Int): List<SpotifyEpisodeDetails> = parseNewEpisodes(ask("EPISODE", limit, offset = 0))

    private suspend fun ask(contentType: String, limit: Int, offset: Int): JsonObject {
        val variables = buildJsonObject {
            put("offset", offset)
            put("limit", limit)
            put("onlyUnPlayedItems", false)
            putJsonArray("includedContentTypes") { add(contentType) }
        }
        return graphqlPost("queryWhatsNewFeed", variables)
    }

    private fun feedIn(response: JsonObject): JsonObject =
        response.obj("data")?.obj("whatsNewFeedItems") ?: throw invalidAnswer("queryWhatsNewFeed")

    private fun parseNewAlbum(row: JsonObject): SpotifyAlbum? {
        val content = row.obj("content") ?: return null
        if (content.str("__typename") != "AlbumResponseWrapper") return null
        val data = content.obj("data") ?: return null
        if (data.str("__typename") != "Album") return null
        val uri = data.str("uri") ?: return null
        return SpotifyAlbum(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            albumType = data.str("albumType")?.lowercase(),
            artists = simpleArtists(data),
            images = coverImages(data),
            releaseDate = data.obj("date")?.str("isoString"),
            uri = uri,
        )
    }

    internal fun parseNewEpisodes(response: JsonObject): List<SpotifyEpisodeDetails> =
        feedIn(response).objects("items").mapNotNull { row -> row.obj("content")?.obj("data")?.let(::parseGqlEpisode) }
}
