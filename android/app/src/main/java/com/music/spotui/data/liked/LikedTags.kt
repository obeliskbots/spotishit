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
package com.music.spotui.data.liked

import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.data.entity.SongsModel
import org.json.JSONArray
import org.json.JSONObject

/**
 * The genres and moods Liked Songs can be filtered by, and the tags of the songs looked up so far.
 *
 * [filters] have their titles in [language] and were read at [filtersAt]. [songs] holds the tags of
 * each song by its Spotify id, read since [songsAt]; a song without tags has an empty list.
 */
internal data class LikedTags(
    val filters: List<Filter> = emptyList(),
    val language: String = "",
    val filtersAt: Long = 0L,
    val songs: Map<String, List<String>> = emptyMap(),
    val songsAt: Long = 0L,
) {
    /** The songs of [list] that carry [tag], in their order. */
    fun matching(list: List<SongsModel>, tag: String): List<SongsModel> =
        list.filter { song -> songs[song.spotifyTrackId]?.contains(tag) == true }

    /** The Spotify ids of the songs in [list] whose tags are not known yet. */
    fun missing(list: List<SongsModel>): List<String> =
        list.map { it.spotifyTrackId }.filter { it.length == TRACK_ID && it !in songs }.distinct()

    /** This value as JSON. Songs share most of their tags, so each names its tags by their number. */
    fun toJson(): JSONObject {
        val numbers = LinkedHashMap<String, Int>()
        val rows = JSONObject()
        for ((id, tags) in songs) rows.put(id, tags.joinToString(" ") { tag -> numbers.getOrPut(tag) { numbers.size }.toString() })
        return JSONObject()
            .put("filters", JSONArray(filters.map { JSONObject().put("title", it.title).put("tag", it.tag) }))
            .put("language", language)
            .put("filtersAt", filtersAt)
            .put("tags", JSONArray(numbers.keys.toList()))
            .put("songs", rows)
            .put("songsAt", songsAt)
    }

    companion object {
        private const val TRACK_ID = 22

        /** The value that [toJson] wrote. */
        fun fromJson(json: JSONObject): LikedTags {
            val filters = json.optJSONArray("filters") ?: JSONArray()
            val tags = json.optJSONArray("tags") ?: JSONArray()
            val names = List(tags.length()) { tags.getString(it) }
            val rows = json.optJSONObject("songs") ?: JSONObject()
            return LikedTags(
                filters = List(filters.length()) { filters.getJSONObject(it).let { row -> Filter(row.getString("title"), row.getString("tag")) } },
                language = json.optString("language"),
                filtersAt = json.optLong("filtersAt"),
                songs = rows.keys().asSequence().associateWith { id ->
                    rows.getString(id).split(' ').filter { it.isNotEmpty() }.map { names[it.toInt()] }
                },
                songsAt = json.optLong("songsAt"),
            )
        }
    }
}
