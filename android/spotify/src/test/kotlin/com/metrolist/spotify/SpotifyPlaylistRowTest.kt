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

import com.metrolist.spotify.models.SpotifyPlaylistTrack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyPlaylistRowTest {
    private fun row(json: String): SpotifyPlaylistTrack = PlaylistCatalog.parseGqlPlaylistRow(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun anEpisodeKeepsItsShowPictureAndAddress() {
        val track = row(
            """{"uid":"u1","itemV2":{"__typename":"EpisodeOrChapterResponseWrapper","_uri":"spotify:episode:4rOoJ6Egrf8K2IrywzwOMk",
              "data":{"__typename":"Episode","name":"Sleep","duration":{"totalMilliseconds":5400000},
              "podcastV2":{"data":{"uri":"spotify:show:1","name":"The Show","coverArt":{"sources":[{"url":"show.jpg"}]}}}}}}""",
        ).track!!
        assertEquals("4rOoJ6Egrf8K2IrywzwOMk", track.episodeId)
        assertEquals("The Show", track.artists.single().name)
        assertEquals("show.jpg", track.album?.images?.first()?.url)
        assertEquals(5_400_000, track.durationMs)
    }

    @Test
    fun aSongIsNoEpisode() {
        val track = row(
            """{"uid":"u1","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:3t8iUSntRaSqsNzAQOX72I","name":"Song",
              "artists":{"items":[{"uri":"spotify:artist:a","profile":{"name":"Singer"}}]}}}}""",
        ).track!!
        assertNull(track.episodeId)
        assertEquals("Singer", track.artists.single().name)
    }

    @Test
    fun aRowWithoutContentStillCounts() {
        val row = row("""{"uid":"u9","itemV2":{"__typename":"NotFound"}}""")
        assertNull(row.track)
        assertEquals("u9", row.uid)
    }

    @Test
    fun aPlaylistsOwnListNamesItsItemsByTheirRowIds() {
        val answer = """{"contents":{"items":[
            {"uri":"spotify:episode:2qOmUR5a3ifxIxu4u25IKW","attributes":{"itemId":"1QvV7DgR13I="}},
            {"uri":"spotify:track:3t8iUSntRaSqsNzAQOX72I","attributes":{}}]}}"""
        assertEquals(
            mapOf("d50bd5ec3811d772" to "spotify:episode:2qOmUR5a3ifxIxu4u25IKW"),
            PlaylistCatalog.playlistAddresses(Json.parseToJsonElement(answer).jsonObject),
        )
    }

    @Test
    fun theDescriptionOfAPlaylistBringsItsFirstRowsUnlessOneHasNoAddress() {
        fun rows(items: String) =
            PlaylistCatalog.headerRows(Json.parseToJsonElement("""{"content":{"items":[$items]}}""").jsonObject).map { it.track?.name }

        val song = """{"uid":"u1","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:3t8iUSntRaSqsNzAQOX72I","name":"Song"}}}"""
        assertEquals(listOf("Song"), rows(song))
        assertEquals(emptyList<String>(), rows("""$song,{"uid":"u9","itemV2":{"__typename":"NotFound"}}"""))
    }
}
