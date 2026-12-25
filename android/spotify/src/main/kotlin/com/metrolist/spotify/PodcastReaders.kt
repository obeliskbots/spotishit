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

import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyShowDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

// Reads the shows and episodes that the answers of the catalog queries contain.

internal fun parseGqlShow(data: JsonObject, uriOverride: String? = null): SpotifyShowDetails? {
    val uri = uriOverride ?: data.str("uri") ?: return null
    val rating = data.obj("rating")?.obj("averageRating")?.str("average")?.toDoubleOrNull()
    val audiobook = data.str("__typename") == "Audiobook" || data.str("mediaType") == "AUDIOBOOK"
    val authors = gqlPeople(data, "authorsV2", "authors")
    if (audiobook) log("D", "audiobook metadata fields: ${data.keys.sorted().joinToString(",")}")
    return SpotifyShowDetails(
        id = uri.substringAfterLast(":"),
        name = data.str("name").orEmpty(),
        publisher = data.obj("publisher")?.str("name") ?: data.str("publisher") ?: authors.firstOrNull().orEmpty(),
        // The HTML description keeps the paragraph breaks that the plain one runs together
        // ("Read by …The most …").
        description = (data.str("htmlDescription")?.let(::plainText)?.trim()?.takeIf { it.isNotEmpty() }
            ?: data.str("description")?.trim()).orEmpty(),
        images = coverImages(data),
        saved = data.bool("saved") ?: false,
        rating = rating?.takeIf { it > 0 },
        topics = data.obj("topics")?.objects("items").orEmpty().mapNotNull { it.str("title") },
        uri = uri,
        audiobook = audiobook,
        authors = authors,
        narrators = gqlPeople(data, "narratorsV2", "narrators"),
    )
}

/**
 * The names in the first of [keys] that lists people. The catalog answers with an array of
 * objects or with an object holding `items`; each entry carries `name`, or `data.name` or
 * `profile.name`.
 */
private fun gqlPeople(data: JsonObject, vararg keys: String): List<String> {
    for (key in keys) {
        val element = data[key]?.takeIf { it !is JsonNull } ?: continue
        val rows = when (element) {
            is JsonArray -> element
            is JsonObject -> element.arr("items") ?: continue
            else -> continue
        }
        val names = rows.filterIsInstance<JsonObject>().mapNotNull { item ->
            (item.str("name") ?: item.obj("data")?.str("name") ?: item.obj("profile")?.str("name"))
                ?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
        if (names.isNotEmpty()) return names
    }
    return emptyList()
}

/** A show as search results and the home feed list it, with fewer details than [parseGqlShow] reads. */
internal fun parseHomeShow(data: JsonObject): SpotifyHomeFeedItem.Show? {
    val uri = data.str("uri") ?: return null
    val name = data.str("name") ?: return null
    val publisher = data.obj("publisher")?.str("name")
        ?: data.obj("authors")?.objects("items")?.firstOrNull()?.str("name")
        ?: data.objects("authors").firstOrNull()?.str("name")
        ?: ""
    val imageUrl = SpotifyImages.largest(coverImages(data))
    val audiobook = data.str("__typename") == "Audiobook" || data.str("mediaType") == "AUDIOBOOK"
    return SpotifyHomeFeedItem.Show(
        uri = uri,
        id = uri.substringAfterLast(":"),
        name = name,
        publisher = publisher,
        imageUrl = imageUrl,
        audiobook = audiobook,
    )
}

/**
 * [html] as plain text: tags removed, common entities decoded and spaces collapsed. Block
 * tags start a new line, and so does a bold lead-in at the very start ("<b>Read by …</b>The
 * …"), which publishers use as a heading.
 */
internal fun plainText(html: String): String =
    HtmlEntities.decode(html.replaceFirst(Regex("(?is)^\\s*<(b|strong)>(.{1,100}?)</\\1>"), "$2\n")
        .replace(Regex("(?i)</(p|div|li)>\\s*<(p|div|li)\\b[^>]*>"), "\n")
        .replace(Regex("(?i)<br\\s*/?>|</?p\\b[^>]*>|</?div\\b[^>]*>|</?li\\b[^>]*>|</h[1-6]>"), "\n")
        .replace(Regex("<[^>]+>"), ""))
        .replace(Regex("[ \t]+"), " ")
        .replace(Regex("\n{3,}"), "\n\n")

internal fun parseGqlEpisode(data: JsonObject): SpotifyEpisodeDetails? {
    val uri = data.str("uri") ?: return null
    if (!uri.startsWith("spotify:episode:")) return null
    val show = data.obj("podcastV2")?.obj("data")
    val played = data.obj("playedState")
    fun JsonObject.long(key: String): Long? = str(key)?.toDoubleOrNull()?.toLong()
    return SpotifyEpisodeDetails(
        id = uri.substringAfterLast(":"),
        name = data.str("name").orEmpty(),
        description = data.str("description")?.trim().orEmpty(),
        durationMs = (data.obj("duration") ?: data.obj("episodeDuration"))?.long("totalMilliseconds") ?: 0L,
        releaseDate = data.obj("releaseDate")?.str("isoString").orEmpty(),
        images = coverImages(data),
        showId = show?.str("uri")?.substringAfterLast(":").orEmpty(),
        showName = show?.str("name").orEmpty(),
        showImages = coverImages(show),
        playedPositionMs = played?.long("playPositionMilliseconds") ?: 0L,
        played = played?.str("state") == "COMPLETED",
        explicit = data.obj("contentRating")?.str("label") == "EXPLICIT",
        playable = data.obj("playability")?.bool("playable") ?: true,
        uri = uri,
    )
}
