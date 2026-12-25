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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The request and the answer of the service that proposes songs for a playlist. */
class SpotifySuggestionsTest {
    @Test
    fun theRequestNamesThePlaylistAndEverySongToLeaveOut() {
        val ids = (1..8).map { "song$it" }
        val request = Json.parseToJsonElement(SpotifySuggestions.songRequest("list", "Road \"trip\"", ids, setOf("shown", "song1"), 20)).jsonObject
        fun texts(key: String) = request.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals("Road \"trip\"", request.getValue("title").jsonPrimitive.content)
        assertEquals("spotify:playlist:list", request.getValue("playlistURI").jsonPrimitive.content)
        assertEquals("20", request.getValue("numResults").jsonPrimitive.content)
        assertEquals(ids.takeLast(6), texts("trackIDs"))
        assertEquals(ids + "shown", texts("trackSkipIDs"))
    }

    @Test
    fun songsAreReadWithTheirPictureAndLength() {
        val songs = SpotifySuggestions.parseSongs(
            """{"recommendedTracks":[
                {"id":"one","name":"First","album":{"id":"a","name":"Album","imageUrl":"small","largeImageUrl":"large"},
                 "duration":201000,"artists":[{"id":"x","name":"Ana"},{"id":"y","name":"Ben"}],"explicit":true},
                {"id":"two","name":"Not here","artists":[],"isCurrentlyPlayable":false},
                {"id":"three","name":"Bare"}]}""",
        )
        assertEquals(listOf("one", "three"), songs.map { it.id })
        val first = songs.first()
        assertEquals("Ana, Ben", first.artists.joinToString { it.name })
        assertEquals(listOf("large", "small"), first.album?.images?.map { it.url })
        assertEquals(201_000, first.durationMs)
        assertTrue(first.explicit)
    }

    @Test
    fun playlistsAreReadFromTheCardsOfTheView() {
        val playlists = SpotifySuggestions.parsePlaylists(
            """{"id":"view","body":[
                {"component":{"id":"glue2:card"},"text":{"title":"No Cap","subtitle":"Cover: Ana"},
                 "images":{"main":{"uri":"picture","placeholder":"playlist"}},"metadata":{"uri":"spotify:playlist:one"}},
                {"text":{"title":"An album"},"metadata":{"uri":"spotify:album:two"}},
                {"text":{"title":"Plain"},"metadata":{"uri":"spotify:playlist:three"}}]}""",
        )
        assertEquals(listOf("one", "three"), playlists.map { it.id })
        assertEquals("No Cap", playlists[0].name)
        assertEquals("Cover: Ana", playlists[0].description)
        assertEquals("picture", playlists[0].images.single().url)
        assertTrue(SpotifySuggestions.parsePlaylists("").isEmpty())
        assertTrue(SpotifySuggestions.parsePlaylists("""{"id":"view"}""").isEmpty())
    }

    @Test
    fun anAnswerWithoutSongsIsEmpty() {
        assertTrue(SpotifySuggestions.parseSongs("").isEmpty())
        assertTrue(SpotifySuggestions.parseSongs("{}").isEmpty())
    }
}
