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
import com.metrolist.spotify.Spotify.TRACKS_PER_DECORATE
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.json
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.resolveToken
import com.metrolist.spotify.SpotifyRequests.spclientJson
import com.metrolist.spotify.models.SpotifyAudioAnalysis
import com.metrolist.spotify.models.SpotifyExternalIds
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyLyricLine
import com.metrolist.spotify.models.SpotifyLyrics
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the catalog and spclient know about single tracks: metadata, lyrics, audio analysis and radio. */
internal object TrackCatalog {
    suspend fun track(trackId: String): SpotifyTrack {
        val token = resolveToken(allowPublicToken = true) ?: throw SpotifyException(401, "Not authenticated")
        val gid = SpotifyIds.toGid(trackId) ?: throw SpotifyException(404, "Not a track id: $trackId")
        val answer = spclientJson("metadata/4/track/$gid?market=from_token", token, "track", trackId)
        return readTrackMetadata(trackId, readObject(answer))
    }

    /** Reads an answer of the metadata service, which names tracks, albums and artists by gid. */
    internal fun readTrackMetadata(trackId: String, data: JsonObject): SpotifyTrack {
        val album = data.obj("album")
        return SpotifyTrack(
            id = trackId,
            name = data.str("name").orEmpty(),
            artists = metadataArtists(data),
            album = album?.let {
                val albumId = SpotifyIds.fromGid(it.str("gid")).orEmpty()
                SpotifySimpleAlbum(
                    id = albumId,
                    name = it.str("name").orEmpty(),
                    images = it.obj("cover_group")?.objects("image").orEmpty().mapNotNull { source ->
                        val file = source.str("file_id") ?: return@mapNotNull null
                        SpotifyImage("https://i.scdn.co/image/$file", source.int("height"), source.int("width"))
                    },
                    releaseDate = metadataDate(it.obj("date")),
                    albumType = it.str("type")?.lowercase(),
                    artists = metadataArtists(it),
                    uri = "spotify:album:$albumId",
                )
            },
            durationMs = data.int("duration") ?: 0,
            explicit = data.bool("explicit") ?: false,
            trackNumber = data.int("number")?.takeIf { it > 0 },
            discNumber = data.int("disc_number")?.takeIf { it > 0 },
            uri = "spotify:track:$trackId",
            popularity = data.int("popularity"),
            externalIds = data.objects("external_id")
                .firstOrNull { it.str("type") == "isrc" }?.let { SpotifyExternalIds(isrc = it.str("id")) },
        )
    }

    private fun metadataArtists(holder: JsonObject): List<SpotifySimpleArtist> =
        holder.objects("artist").map { artist ->
            val id = SpotifyIds.fromGid(artist.str("gid"))
            SpotifySimpleArtist(id = id, name = artist.str("name").orEmpty(), uri = id?.let { "spotify:artist:$it" })
        }

    /** `2019-12-13`, or only the year, or year and month, when the release names no more. */
    private fun metadataDate(date: JsonObject?): String? {
        val parts = listOfNotNull(date?.int("year"), date?.int("month"), date?.int("day"))
        return parts.joinToString("-") { it.toString().padStart(2, '0') }.ifEmpty { null }
    }

    suspend fun tracksMetadata(trackIds: List<String>): List<SpotifyTrack> {
        val ids = trackIds.filter { it.isNotBlank() }.distinct()
        require(ids.size <= TRACKS_PER_DECORATE) { "At most $TRACKS_PER_DECORATE tracks per request" }
        if (ids.isEmpty()) return emptyList()
        val variables = buildJsonObject {
            putJsonArray("uris") { ids.forEach { add("spotify:track:$it") } }
        }
        val rows = queryData("decorateContextTracks", variables, allowPublicToken = true)?.objects("tracks").orEmpty()
        return rows
            .filter { it.str("__typename") == "Track" }
            .map { parseGqlTrack(it) }
            .filter { it.id.isNotBlank() }
    }

    suspend fun lyrics(trackId: String): SpotifyLyrics {
        val path = "color-lyrics/v2/track/$trackId?format=json&vocalRemoval=false&market=from_token"
        val lyrics = readObject(spclientJson(path, accountToken(), "lyrics", trackId)).obj("lyrics")
            ?: throw invalidAnswer("color-lyrics")
        val synced = lyrics.str("syncType") == "LINE_SYNCED"
        val lines = lyrics.objects("lines").mapNotNull { line ->
            val words = line.str("words")?.takeIf { it.isNotBlank() && it != "♪" } ?: return@mapNotNull null
            SpotifyLyricLine(startMs = line.str("startTimeMs")?.toLongOrNull() ?: 0L, words = words)
        }
        if (lines.isEmpty()) throw SpotifyException(404, "Empty lyrics for $trackId")
        log("D", "lyrics($trackId) OK — ${lines.size} lines, synced=$synced")
        return SpotifyLyrics(synced = synced, lines = lines)
    }

    suspend fun audioAnalysis(trackId: String): SpotifyAudioAnalysis {
        val path = "audio-attributes/v1/audio-analysis/$trackId?format=json"
        return json.decodeFromString(spclientJson(path, accountToken(), "audio-analysis", trackId))
    }

    suspend fun radio(trackId: String, limit: Int): List<SpotifyTrack> {
        val playlistId = radioPlaylistId(trackId)
        val tracks = PlaylistCatalog.tracks(playlistId, limit = limit, offset = 0)
            .items.mapNotNull { it.track }.filter { it.id.isNotEmpty() }
        log("D", "trackRadio($trackId) OK — station $playlistId, ${tracks.size} tracks")
        return tracks
    }

    suspend fun radioPlaylistId(trackId: String): String {
        val path = "inspiredby-mix/v2/seed_to_playlist/spotify:track:$trackId?response-format=json"
        val station = readObject(spclientJson(path, accountToken(), "track-radio", trackId))
            .objects("mediaItems").firstOrNull()?.str("uri")
            ?: throw SpotifyException(500, "No station playlist for $trackId")
        return station.substringAfterLast(":")
    }

    suspend fun recommended(trackId: String): List<SpotifyTrack> {
        val variables = buildJsonObject { put("uri", "spotify:track:$trackId") }
        val rows = queryData("internalLinkRecommenderTrack", variables, allowPublicToken = true)
            ?.obj("seoRecommendedTrack")?.objects("items").orEmpty()
        return rows.mapNotNull { row ->
            val track = row.obj("data") ?: return@mapNotNull null
            parseGqlTrack(track, uriOverride = row.str("_uri") ?: track.str("uri")).takeIf { it.id.isNotEmpty() }
        }
    }
}
