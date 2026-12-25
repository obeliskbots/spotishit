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
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads a catalog search answer in the shape the service sends it. */
class SpotifySearchTest {
    private fun read(sections: String) = SearchCatalog.readSearch(Json.parseToJsonElement("{$sections}").jsonObject, limit = 20, offset = 0)

    private val cover = """"coverArt":{"sources":[{"height":64,"url":"https://images/small","width":64},
        {"height":640,"url":"https://images/large","width":640}]}"""

    @Test
    fun podcastsAndEpisodesComeWithTheSongs() {
        val show = """{"__typename":"PodcastResponseWrapper","data":{"__typename":"Podcast",$cover,"mediaType":"MIXED",
            "name":"Morning Talk","publisher":{"name":"Some Studio"},"uri":"spotify:show:s"}}"""
        val episode = """{"__typename":"EpisodeResponseWrapper","data":{"__typename":"Episode",$cover,
            "contentRating":{"label":"NONE"},"duration":{"totalMilliseconds":60000},"name":"Pilot",
            "podcastV2":{"data":{"name":"Morning Talk","uri":"spotify:show:s"}},"uri":"spotify:episode:e"}}"""
        val found = read(""""podcasts":{"items":[$show,$show]},"episodes":{"items":[$episode]}""")

        val podcast = found.shows.single()
        assertEquals(listOf("s", "Morning Talk", "Some Studio", "https://images/large"),
            listOf(podcast.id, podcast.name, podcast.publisher, podcast.imageUrl))
        val pilot = found.episodes.single()
        assertEquals(listOf("e", "Pilot", "Morning Talk", 60_000L), listOf(pilot.id, pilot.name, pilot.showName, pilot.durationMs))
    }

    @Test
    fun explicitSongsAreMarked() {
        fun song(id: String, label: String) = """{"item":{"__typename":"TrackResponseWrapper","data":{"__typename":"Track","name":"$id",
            "contentRating":{"label":"$label"},"uri":"spotify:track:$id"}}}"""
        val found = read(""""tracksV2":{"items":[${song("a", "EXPLICIT")},${song("b", "NONE")}]}""")
        assertEquals(listOf(true, false), found.tracks?.items?.map { it.explicit })
    }

    @Test
    fun missingAndUnreadablePartsAreLeftOut() {
        val found = read(""""podcasts":{"items":[null,{"__typename":"NotFound"}]}""")
        assertTrue(found.shows.isEmpty() && found.episodes.isEmpty())
        assertEquals(emptyList<Any>(), found.tracks?.items)
    }
}
