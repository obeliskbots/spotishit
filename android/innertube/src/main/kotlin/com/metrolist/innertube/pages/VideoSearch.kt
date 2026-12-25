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

package com.metrolist.innertube.pages

import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reads the search answer of the YouTube website, whose rows differ from those of YouTube Music. */
object VideoSearch {
    /** The videos of the answer [json], each with its channel as the artist. */
    fun parse(json: String): List<SongItem> {
        val sections = Json.parseToJsonElement(json)
            .at("contents", "twoColumnSearchResultsRenderer", "primaryContents", "sectionListRenderer", "contents")
        return sections.items()
            .flatMap { it.at("itemSectionRenderer", "contents").items() }
            .mapNotNull { row -> row.at("videoRenderer")?.let(::video) }
            .distinctBy { it.id }
    }

    private fun video(row: JsonElement): SongItem? {
        val id = row.at("videoId").text() ?: return null
        val title = row.at("title").runs() ?: return null
        val seconds = seconds(row.at("lengthText", "simpleText").text()) ?: return null
        val channel = row.at("ownerText").runs()
        val picture = row.at("thumbnail", "thumbnails").items().lastOrNull()?.at("url").text()
        return SongItem(
            id = id,
            title = title,
            artists = listOfNotNull(channel?.let { Artist(it.removeSuffix(TOPIC), null) }),
            duration = seconds,
            thumbnail = picture.orEmpty(),
        )
    }

    /** The seconds of a length such as "3:07" or "1:02:15", or null for another text. */
    internal fun seconds(length: String?): Int? {
        val parts = length?.split(':')?.map { it.toIntOrNull() ?: return null } ?: return null
        return parts.fold(0) { sum, part -> sum * 60 + part }.takeIf { it > 0 }
    }

    private fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { element, key -> (element as? JsonObject)?.get(key) }

    private fun JsonElement?.items(): List<JsonElement> = (this as? JsonArray).orEmpty()

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.runs(): String? = at("runs").items().joinToString("") { it.at("text").text().orEmpty() }.ifBlank { null }

    /** Ends the name of a channel that YouTube makes for an artist. */
    private const val TOPIC = " - Topic"
}
