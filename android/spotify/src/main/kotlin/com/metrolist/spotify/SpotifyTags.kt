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

import com.metrolist.http.HttpResponse
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Requests the genres and moods that Liked Songs can be filtered by, and the tags of single songs.
 *
 * The first comes from spclient's `content-filter` service: a list of titles in the listener's
 * language, each with a query such as `tags contains pop`. The second comes from its
 * `extended-metadata` service, which speaks Protobuf:
 *
 *   BatchedEntityRequest { repeated EntityRequest { string entity_uri = 1;
 *                          repeated ExtensionQuery { ExtensionKind extension_kind = 1 } query = 2 } entity_request = 2 }
 *   BatchedExtensionResponse { repeated EntityExtensionDataArray { repeated EntityExtensionData {
 *                              string entity_uri = 2; google.protobuf.Any extension_data = 3 } extension_data = 3 } = 2 }
 *   ExtensionDescriptorData { repeated ExtensionDescriptor { string text = 1 } descriptors = 1 }
 *
 * The session token is the same one the lyrics and Canvas requests use.
 */
object SpotifyTags {
    private const val FILTERS = "https://spclient.wg.spotify.com/content-filter/v1/liked-songs?subjective=true&market=from_token"
    private const val METADATA = "https://spclient.wg.spotify.com/extended-metadata/v0/extended-metadata"
    private const val TRACK_DESCRIPTOR = 6L
    private const val QUERY = "tags contains "
    private const val TRACK = "spotify:track:"

    /** The most songs one request of [ofTracks] asks for. */
    const val BATCH = 500

    /** A genre or mood: the [title] shown to the listener and the [tag] its songs carry. */
    data class Filter(val title: String, val tag: String)

    /**
     * The genres and moods found in the listener's Liked Songs, the most fitting first, with titles
     * in [language] (an `Accept-Language` value). Empty when the listener has few Liked Songs.
     */
    suspend fun likedSongsFilters(language: String): Result<List<Filter>> = request("content-filter") { token ->
        SpotifyCanvas.client.get(FILTERS) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
            header("Accept-Language", language)
        }
    }.mapCatching { parseFilters(it.bodyAsText()) }

    /**
     * The tags of the songs [trackIds], at most [BATCH] of them. A song the service knows no tags
     * of has an empty list; one that is missing from the answer was not looked up.
     */
    suspend fun ofTracks(trackIds: List<String>): Result<Map<String, List<String>>> = request("track-tags") { token ->
        SpotifyCanvas.client.post(METADATA) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/protobuf")
            setBody(tagRequest(trackIds), SpotifyCanvas.PROTOBUF)
        }
    }.mapCatching { parseTags(it.readRawBytes()) }

    internal suspend fun request(name: String, send: suspend (token: String) -> HttpResponse): Result<HttpResponse> = runCatching {
        val token = Spotify.accessToken?.takeIf { it.isNotBlank() } ?: throw Spotify.SpotifyException(401, "Not authenticated")
        val response = send(token)
        Spotify.hooks.recordNetworkRequest(name, "", response.status.value)
        if (response.status.value !in 200..299) throw Spotify.SpotifyException(response.status.value, "$name HTTP ${response.status.value}")
        response
    }.onFailure { if (it is CancellationException) throw it }

    internal fun parseFilters(answer: String): List<Filter> {
        // The service answers without content when there is nothing to filter by.
        if (answer.isBlank()) return emptyList()
        return Json.parseToJsonElement(answer).jsonObject["contentFilters"]?.jsonArray.orEmpty().mapNotNull { entry ->
            val title = entry.jsonObject["title"]?.jsonPrimitive?.content.orEmpty()
            val query = entry.jsonObject["query"]?.jsonPrimitive?.content.orEmpty()
            if (title.isBlank() || !query.startsWith(QUERY)) null else Filter(title, query.removePrefix(QUERY).trim())
        }
    }

    internal fun tagRequest(trackIds: List<String>): ByteArray {
        val query = ProtoWriter().varint(1, TRACK_DESCRIPTOR).toByteArray()
        val body = ProtoWriter()
        for (id in trackIds) body.bytes(2, ProtoWriter().string(1, TRACK + id).bytes(2, query).toByteArray())
        return body.toByteArray()
    }

    internal fun parseTags(answer: ByteArray): Map<String, List<String>> {
        val tags = HashMap<String, List<String>>()
        ProtoReader(answer).each(2) { array ->
            array.each(3) { entity ->
                var id = ""
                val texts = ArrayList<String>()
                while (entity.next()) {
                    when (entity.field) {
                        2 -> id = entity.string().removePrefix(TRACK)
                        3 -> ProtoReader(entity.bytes()).each(2) { data ->
                            data.each(1) { descriptor -> descriptor.text(1)?.let(texts::add) }
                        }
                        else -> entity.skip()
                    }
                }
                if (id.isNotEmpty()) tags[id] = texts
            }
        }
        return tags
    }

    /** Calls [read] for every nested message in the field [number]; the other fields are passed over. */
    private inline fun ProtoReader.each(number: Int, read: (ProtoReader) -> Unit) {
        while (next()) if (field == number && isBytes) read(ProtoReader(bytes())) else skip()
    }

    /** The text in the field [number], or null when the message has none. */
    private fun ProtoReader.text(number: Int): String? {
        while (next()) if (field == number && isBytes) return string() else skip()
        return null
    }
}
