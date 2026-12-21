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

package com.music.spotui.play

import com.music.spotui.playlistedit.AddCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Song lookups for the Add to this playlist page, made with the same requests and the same
 * in-memory answers as the Search page ([SearchApi]): the quick suggestion request answers while
 * the listener types, and the full catalog request adds the rest of the songs once typing pauses.
 * Answers that either page has read are reused by the other.
 */
object TrackSearch {
    /** The text as answers are filed under: accents removed, lower case, single spaces. */
    fun key(text: String): String = SearchApi.norm(text)

    /** True when the suggestion answer held for [key] was read within the last three minutes. */
    fun fresh(key: String): Boolean = SearchApi.fresh(SearchApi.cachedSuggest(key))

    /** The songs of the suggestion answer held for exactly [key], or null when none is held. */
    fun cachedSuggestions(key: String): List<AddCandidate>? =
        SearchApi.cachedSuggest(key)?.hits?.let(::songs)

    /** The songs of the full answer held for exactly [key], or null when none is held. */
    fun cachedFull(key: String): List<AddCandidate>? =
        SearchApi.cachedFull(key)?.tracks?.let(::songs)

    /**
     * The songs of the suggestion answer held for the longest shorter text, keeping only those
     * that contain every word of [key], as the Search page shows them while a new answer is read.
     */
    fun prefixMatches(key: String): List<AddCandidate> {
        val prefix = SearchApi.bestPrefix(key) ?: return emptyList()
        val words = key.split(' ').filter { it.isNotEmpty() }
        return songs(prefix.hits.filter { hit ->
            val hay = SearchApi.norm(hit.title + " " + hit.artists)
            words.all { it in hay }
        })
    }

    /** Reads the suggestion answer for [text] and returns its songs. */
    suspend fun suggestions(text: String): List<AddCandidate> = withContext(Dispatchers.IO) {
        songs(SearchApi.suggest(text).hits)
    }

    /** Reads the full catalog answer for [text] and returns its songs, at most [limit]. */
    suspend fun full(text: String, limit: Int = 30): List<AddCandidate> = withContext(Dispatchers.IO) {
        songs(SearchApi.full(text, limit).tracks)
    }

    /** The song hits of [hits] as Add page rows, one per song. */
    private fun songs(hits: List<SearchApi.Hit>): List<AddCandidate> =
        hits.asSequence()
            .filter { it.type == SearchApi.TRACK && it.id.isNotBlank() }
            .map { AddCandidate(it.id, it.title, it.artists, it.image, it.durationMs, it.explicit) }
            .distinctBy { it.id }
            .toList()
}
