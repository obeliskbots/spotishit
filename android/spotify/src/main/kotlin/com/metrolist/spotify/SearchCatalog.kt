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

import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistOwner
import com.metrolist.spotify.models.SpotifySearchResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Searches the catalog (GQL: searchDesktop). One answer holds results of every kind. */
internal object SearchCatalog {
    suspend fun search(query: String, limit: Int, offset: Int): SpotifySearchResult =
        readSearch(ask(query, limit, offset), limit, offset)

    suspend fun shows(query: String, audiobooks: Boolean, limit: Int): List<SpotifyHomeFeedItem.Show> =
        foundItems(ask(query, limit, offset = 0), if (audiobooks) "audiobooks" else "podcasts", ::parseHomeShow)
            .map { if (audiobooks) it.copy(audiobook = true) else it }
            .distinctBy { it.id }

    private suspend fun ask(query: String, limit: Int, offset: Int): JsonObject {
        val variables = buildJsonObject {
            put("searchTerm", query)
            put("offset", offset)
            put("limit", limit)
            put("numberOfTopResults", 5)
            put("includeAudiobooks", true)
            put("includeArtistHasConcertsField", false)
            put("includePreReleases", false)
            put("includeLocalConcertsField", false)
            put("includeAuthors", false)
        }
        return queryData("searchDesktop", variables, allowPublicToken = true)?.obj("searchV2")
            ?: throw invalidAnswer("searchDesktop")
    }

    /** Reads the results of every kind out of one catalog search answer. */
    internal fun readSearch(searchData: JsonObject, limit: Int, offset: Int): SpotifySearchResult {
        val trackSection = searchData.obj("tracksV2")
        val tracks = trackSection?.objects("items").orEmpty().mapNotNull { row ->
            val wrapper = row.obj("item") ?: return@mapNotNull null
            val data = dataOf(wrapper, "Track") ?: return@mapNotNull null
            parseGqlTrack(data, uriOverride = wrapper.str("_uri") ?: wrapper.str("uri"))
        }
        return SpotifySearchResult(
            tracks = SpotifyPaging(items = tracks, total = trackSection?.int("totalCount") ?: 0, limit = limit, offset = offset),
            albums = page(searchData.obj("albumsV2"), "Album", limit, offset, ::parseGqlSearchAlbum),
            artists = page(searchData.obj("artists"), "Artist", limit, offset, ::parseGqlSearchArtist),
            playlists = page(searchData.obj("playlists"), "Playlist", limit, offset, ::parseGqlSearchPlaylist),
            shows = foundItems(searchData, "podcasts", ::parseHomeShow).distinctBy { it.id },
            episodes = foundItems(searchData, "episodes", ::parseGqlEpisode).distinctBy { it.id },
        )
    }

    /** What [wrapper] holds when that is an entry of [kind], such as `Album`. */
    private fun dataOf(wrapper: JsonObject, kind: String): JsonObject? {
        if (wrapper.str("__typename") != kind + "ResponseWrapper") return null
        return wrapper.obj("data")?.takeIf { it.str("__typename") == kind }
    }

    /** The entries of [kind] in one section, read with [parse]; null when there are none. */
    private fun <T> page(
        section: JsonObject?,
        kind: String,
        limit: Int,
        offset: Int,
        parse: (JsonObject) -> T,
    ): SpotifyPaging<T>? {
        val items = section?.objects("items").orEmpty().mapNotNull { row -> dataOf(row, kind)?.let(parse) }
        if (items.isEmpty()) return null
        return SpotifyPaging(items = items, total = section?.int("totalCount") ?: 0, limit = limit, offset = offset)
    }

    /** The entries of one [section] of a catalog search answer, read with [parse]. */
    private fun <T : Any> foundItems(searchData: JsonObject, section: String, parse: (JsonObject) -> T?): List<T> =
        searchData.obj(section)?.objects("items").orEmpty().mapNotNull { row ->
            (row.obj("data") ?: row.obj("item")?.obj("data"))?.let(parse)
        }

    private fun parseGqlSearchAlbum(data: JsonObject): SpotifyAlbum {
        val uri = data.str("uri") ?: ""
        return SpotifyAlbum(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            albumType = data.str("type")?.lowercase(),
            artists = simpleArtists(data),
            images = coverImages(data),
            releaseDate = data.obj("date")?.int("year")?.toString(),
            uri = uri.ifEmpty { null },
        )
    }

    private fun parseGqlSearchArtist(data: JsonObject): SpotifyArtist {
        val uri = data.str("uri") ?: ""
        return SpotifyArtist(
            id = uri.substringAfterLast(":"),
            name = data.obj("profile")?.str("name") ?: "",
            images = artistImages(data),
            uri = uri.ifEmpty { null },
        )
    }

    private fun parseGqlSearchPlaylist(data: JsonObject): SpotifyPlaylist {
        val uri = data.str("uri") ?: ""
        val ownerData = data.obj("ownerV2")?.obj("data")
        val ownerUri = ownerData?.str("uri") ?: ""

        return SpotifyPlaylist(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            description = data.str("description"),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner =
                SpotifyPlaylistOwner(
                    id = ownerUri.substringAfterLast(":"),
                    displayName = ownerData?.str("name"),
                    uri = ownerUri.ifEmpty { null },
                ),
            uri = uri.ifEmpty { null },
        )
    }
}
