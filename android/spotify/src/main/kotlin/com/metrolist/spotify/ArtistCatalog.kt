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

import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.spclientJson
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Artists: their page (GQL: queryArtistOverview), their whole discography and their "About" photo. */
internal object ArtistCatalog {
    suspend fun artist(artistId: String): SpotifyArtist {
        val artist = artistUnion(artistId)
        return SpotifyArtist(
            id = artistId,
            name = artist.obj("profile")?.str("name") ?: "",
            images = artistImages(artist),
            uri = "spotify:artist:$artistId",
        )
    }

    suspend fun topTracks(artistId: String, market: String? = null): List<SpotifyTrack> =
        topTrackObjects(artistUnion(artistId, market)).map { parseGqlTrack(it) }

    suspend fun relatedArtists(artistId: String): List<SpotifyArtist> = relatedArtistsIn(artistUnion(artistId))

    suspend fun overview(artistId: String): SpotifyArtistOverview {
        val artist = artistUnion(artistId)
        val profile = artist.obj("profile")
        val visuals = artist.obj("visuals")
        return SpotifyArtistOverview(
            id = artistId,
            name = profile?.str("name") ?: "",
            verified = profile?.str("verified").toBoolean(),
            // Monthly listeners can arrive as a number or a string — read content.
            monthlyListeners = artist.obj("stats")?.str("monthlyListeners")?.toLongOrNull(),
            // The text is sent as HTML, with links to other artists in it.
            biography = (profile?.obj("biography")?.str("text") ?: profile?.str("biography"))?.let { plainText(it).trim() },
            avatarImages = artistImages(artist),
            headerImages = parseGqlImages(visuals?.obj("headerImage")?.arr("sources")),
            // First gallery photo: usually a large press photo, used when no header image exists.
            galleryImages = parseGqlImages(
                visuals?.obj("gallery")?.objects("items")?.firstOrNull()?.arr("sources"),
            ),
            topTracks = topTrackObjects(artist).map { track ->
                ArtistOverviewTrack(track = parseGqlTrack(track), playcount = track.str("playcount")?.toLongOrNull())
            },
            popularReleases = releasesIn(artist.obj("discography")),
            // Albums/compilations this artist appears on (features).
            appearsOn = artist.obj("relatedContent")?.obj("appearsOn")?.objects("items").orEmpty()
                .mapNotNull { parseRelease(it, type = null) },
            relatedArtists = relatedArtistsIn(artist),
        )
    }

    /** The answer of the query behind an artist's page. */
    private suspend fun artistUnion(artistId: String, market: String? = null): JsonObject {
        val variables = buildJsonObject {
            put("uri", "spotify:artist:$artistId")
            put("locale", "")
            if (!market.isNullOrBlank()) put("market", market)
        }
        return queryData("queryArtistOverview", variables, allowPublicToken = true)?.obj("artistUnion")
            ?: throw invalidAnswer("queryArtistOverview")
    }

    private fun topTrackObjects(artist: JsonObject): List<JsonObject> =
        artist.obj("discography")?.obj("topTracks")?.objects("items").orEmpty().mapNotNull { it.obj("track") }

    private fun relatedArtistsIn(artist: JsonObject): List<SpotifyArtist> =
        artist.obj("relatedContent")?.obj("relatedArtists")?.objects("items").orEmpty()
            .mapNotNull(::parseGqlArtist)

    /**
     * The releases on an artist's page, newest first. Spotify groups them under several nodes —
     * a curated `popularReleases` plus `albums`, `singles` and `compilations`. All of them are
     * gathered, so that the page shows more than the handful Spotify highlights.
     */
    private fun releasesIn(discography: JsonObject?): List<SpotifyAlbum> {
        // The typed nodes come first, so that of a release named twice the entry with the
        // (correct) type of its node stays, and not what popularReleases claims.
        val nodes = listOf(
            "albums" to "album",
            "singles" to "single",
            "compilations" to "compilation",
            "popularReleases" to null,
        )
        return nodes
            .flatMap { (node, type) -> discography?.obj(node)?.objects("items").orEmpty().mapNotNull { parseRelease(it, type) } }
            .distinctBy { it.id }
            .sortedByDescending { it.releaseDate?.toIntOrNull() ?: 0 }
    }

    /**
     * A release on an artist's page. [type] is the kind that its node stands for. It has
     * precedence, because the release's own `type` field is often missing or wrong.
     */
    private fun parseRelease(row: JsonObject, type: String?): SpotifyAlbum? {
        val release = mainEdition(row)
        val uri = release.str("uri")
        return SpotifyAlbum(
            id = uri?.substringAfterLast(":") ?: release.str("id") ?: return null,
            name = release.str("name") ?: "",
            albumType = type ?: release.str("type")?.lowercase(),
            images = coverImages(release),
            releaseDate = release.obj("date")?.int("year")?.toString(),
            uri = uri,
        )
    }

    /** The release of [row]. A row can group the editions of one release; the first is the main edition. */
    private fun mainEdition(row: JsonObject): JsonObject =
        row.obj("releases")?.objects("items")?.firstOrNull() ?: row

    suspend fun discography(artistId: String, maxItems: Int, pageSize: Int): List<SpotifyAlbum> {
        val releases = LinkedHashMap<String, SpotifyAlbum>()
        var offset = 0
        var total = Int.MAX_VALUE
        while (offset < total && offset < maxItems) {
            val page = discographyPage(artistId, offset, pageSize)
            total = page.int("totalCount") ?: total
            val rows = page.arr("items").orEmpty()
            if (rows.isEmpty()) break
            for (row in rows.filterIsInstance<JsonObject>()) {
                val release = parseFullRelease(mainEdition(row)) ?: continue
                releases.putIfAbsent(release.id, release)
            }
            val next = page.obj("pagingInfo")?.int("nextOffset")
            offset = if (next != null && next > offset) next else offset + rows.size
        }
        log("D", "artistDiscography($artistId): ${releases.size} releases (total=$total)")
        return releases.values.toList()
    }

    private suspend fun discographyPage(artistId: String, offset: Int, limit: Int): JsonObject {
        val variables = buildJsonObject {
            put("uri", "spotify:artist:$artistId")
            put("offset", offset)
            put("limit", limit)
            put("order", "DATE_DESC")
        }
        return queryData("queryArtistDiscographyAll", variables, allowPublicToken = true)
            ?.obj("artistUnion")?.obj("discography")?.obj("all")
            ?: throw invalidAnswer("queryArtistDiscographyAll")
    }

    /** A release of the whole discography, which names its artists, its full date and its number of tracks. */
    private fun parseFullRelease(release: JsonObject): SpotifyAlbum? {
        val uri = release.str("uri") ?: return null
        val id = uri.substringAfterLast(":").ifBlank { return null }
        val date = release.obj("date")
        return SpotifyAlbum(
            id = id,
            name = release.str("name") ?: "",
            albumType = release.str("type")?.lowercase(),
            artists = simpleArtists(release),
            images = coverImages(release),
            releaseDate = date?.str("isoString")?.take(10)?.takeIf { it.length >= 4 } ?: date?.int("year")?.toString(),
            totalTracks = release.obj("tracks")?.int("totalCount") ?: 0,
            uri = uri,
        )
    }

    suspend fun aboutImage(artistId: String): String? {
        val path = "creatorabout/v0/artist-insights/$artistId?format=json&locale=en"
        return readObject(spclientJson(path, accountToken(), "artist-about", artistId))
            .obj("headerImage")?.str("uri")?.takeIf { it.isNotBlank() }
    }
}
