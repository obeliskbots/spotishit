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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads the addresses and playlist rows of files that listeners added to playlists themselves. */
class SpotifyLocalFileTest {
    @Test
    fun theAddressHoldsTheTagsAndTheLength() {
        assertEquals(SpotifyLocalFile("Juice WRLD", "4", "No Hook", 140_000), SpotifyLocalFile.of("spotify:local:Juice+WRLD:4:No+Hook:140"))
        assertEquals(
            SpotifyLocalFile("La:Sadie's", "", "Setsudan (100% live)", 232_000),
            SpotifyLocalFile.of("spotify:local:La%3ASadie%27s::Setsudan+%28100%25+live%29:232"),
        )
        assertEquals(SpotifyLocalFile("", "", "ステラブリーズ", 98_000), SpotifyLocalFile.of("spotify:local:::%E3%82%B9%E3%83%86%E3%83%A9%E3%83%96%E3%83%AA%E3%83%BC%E3%82%BA:98"))
    }

    @Test
    fun theAddressOfAFileGivesTheSameFile() {
        assertEquals("spotify:local:Juice+WRLD:4:No+Hook:140", SpotifyLocalFile("Juice WRLD", "4", "No Hook", 140_400).address)
        val awkward = SpotifyLocalFile("La:Sadie's", "", "Setsudan (100% live) + ステラ", 232_000)
        assertEquals(awkward, SpotifyLocalFile.of(awkward.address))
    }

    @Test
    fun incompleteAndOtherAddresses() {
        assertEquals(SpotifyLocalFile("", "", "", 0), SpotifyLocalFile.of("spotify:local:"))
        assertEquals("100% mine", SpotifyLocalFile.of("spotify:local:::100% mine:x")?.title)
        assertNull(SpotifyLocalFile.of("spotify:track:6UelLqGlWMcVH1E5c4H7lY"))
        assertNull(SpotifyLocalFile.of(null))
        assertFalse(SpotifyLocalFile.isAddress("content://media/external/audio/media/5"))
    }

    @Test
    fun aPlaylistRowOfALocalFileHasItsTagsAndNoId() {
        val row = """{"__typename":"LocalTrack","albumName":"4","artistName":"Juice WRLD","localTrackDuration":{"totalMilliseconds":140000},
            "name":"No Hook","uri":"spotify:local:Juice+WRLD:4:No+Hook:140"}"""
        val track = parseGqlTrack(Json.parseToJsonElement(row).jsonObject)
        assertEquals(listOf("", "No Hook", listOf("Juice WRLD"), "4", 140_000, false),
            listOf(track.id, track.name, track.artists.map { it.name }, track.album?.name, track.durationMs, track.isPlayable))
        assertTrue(track.isLocal)
        assertEquals("spotify:local:Juice+WRLD:4:No+Hook:140", track.uri)
    }
}
