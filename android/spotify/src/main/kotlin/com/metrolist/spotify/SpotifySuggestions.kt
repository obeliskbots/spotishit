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

import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Requests what the catalogue proposes at the end of a playlist: songs that go with it, from
 * spclient's `playlistextender` service, and playlists like it, from a view of its `vanilla`
 * service.
 */
object SpotifySuggestions {
    private const val EXTENDER = "https://spclient.wg.spotify.com/playlistextender/v2/extendp"

    private const val SIMILAR = "https://spclient.wg.spotify.com/vanilla/v1/views/hub2/nft/recommendations-in-free-tier-playlist"
    private const val VERSION = "9.2.0.2053"
    private const val PLAYLIST = "spotify:playlist:"

    /** How many of the playlist's last songs the request names, as the official app does. */
    private const val NEAR = 6

    /**
     * At most [count] songs that go with the playlist [playlistId] called [name], best first.
     * [trackIds] are its songs in order; neither they nor the songs in [skip] are proposed.
     */
    suspend fun songsFor(
        playlistId: String,
        name: String,
        trackIds: List<String>,
        skip: Set<String>,
        count: Int,
    ): Result<List<SpotifyTrack>> = SpotifyTags.request("playlist-extender") { token ->
        SpotifyCanvas.client.post(EXTENDER) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
            setJson(songRequest(playlistId, name, trackIds, skip, count))
        }
    }.mapCatching { parseSongs(it.bodyAsText()) }

    /**
     * Playlists like [playlistId], in the service's order, with names and descriptions in
     * [language], a two-letter code, for the listener's [region].
     */
    suspend fun similarPlaylists(playlistId: String, language: String, region: String): Result<List<SpotifyPlaylist>> =
        SpotifyTags.request("similar-playlists") { token ->
            val now = java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            fun enc(value: Any): String = java.net.URLEncoder.encode(value.toString(), "UTF-8").replace("+", "%20")
            val query = "signal=" + enc("playlistURI:$PLAYLIST$playlistId") +
                "&region=" + enc(region) + "&locale=" + enc(language) + "&dt=" + enc(now) + "&version=" + enc(VERSION)
            SpotifyCanvas.client.get("$SIMILAR?$query") {
                header("Authorization", "Bearer $token")
                header("Accept", "application/json")
                header("Accept-Language", language)
            }
        }.mapCatching { parsePlaylists(it.bodyAsText()) }

    internal fun songRequest(playlistId: String, name: String, trackIds: List<String>, skip: Set<String>, count: Int): String =
        buildJsonObject {
            put("title", name)
            put("numResults", count)
            put("playlistURI", PLAYLIST + playlistId)
            putJsonArray("trackIDs") { trackIds.takeLast(NEAR).forEach { add(it) } }
            putJsonArray("trackSkipIDs") { (trackIds + skip).distinct().forEach { add(it) } }
        }.toString()

    internal fun parseSongs(answer: String): List<SpotifyTrack> {
        if (answer.isBlank()) return emptyList()
        return Json.parseToJsonElement(answer).jsonObject["recommendedTracks"]?.jsonArray.orEmpty().mapNotNull { entry ->
            val song = entry.jsonObject
            val id = song.text("id").ifBlank { return@mapNotNull null }
            if (song["isCurrentlyPlayable"]?.jsonPrimitive?.booleanOrNull == false) return@mapNotNull null
            val album = song.child("album")
            SpotifyTrack(
                id = id,
                name = song.text("name"),
                artists = song["artists"]?.jsonArray.orEmpty().map { SpotifySimpleArtist(id = it.jsonObject.text("id"), name = it.jsonObject.text("name")) },
                album = album?.let {
                    val images = listOf(it.text("largeImageUrl") to 640, it.text("imageUrl") to 300).filter { image -> image.first.isNotBlank() }
                    SpotifySimpleAlbum(id = it.text("id"), name = it.text("name"), images = images.map { (url, size) -> SpotifyImage(url, size, size) })
                },
                durationMs = song["duration"]?.jsonPrimitive?.intOrNull ?: 0,
                explicit = (song["explicit"] ?: song["isExplicit"])?.jsonPrimitive?.booleanOrNull == true,
                uri = "spotify:track:$id",
            )
        }
    }

    /** Reads the cards of a view: the address, title, subtitle and picture of each playlist. */
    internal fun parsePlaylists(answer: String): List<SpotifyPlaylist> {
        if (answer.isBlank()) return emptyList()
        return Json.parseToJsonElement(answer).jsonObject["body"]?.jsonArray.orEmpty().mapNotNull { entry ->
            val card = entry.jsonObject
            val uri = card.child("metadata")?.text("uri").orEmpty()
            if (!uri.startsWith(PLAYLIST)) return@mapNotNull null
            SpotifyPlaylist(
                id = uri.removePrefix(PLAYLIST),
                name = card.child("text")?.text("title").orEmpty(),
                description = card.child("text")?.text("subtitle"),
                images = listOfNotNull(card.child("images")?.child("main")?.text("uri")?.takeIf { it.isNotBlank() }?.let { SpotifyImage(it) }),
                uri = uri,
            )
        }
    }

    private fun JsonObject.child(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.text(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
}
