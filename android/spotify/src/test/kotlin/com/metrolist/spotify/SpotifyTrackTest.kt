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
import org.junit.Assert.assertNull
import org.junit.Test

/** Reads an answer of the track metadata service, and turns its gids into catalog ids. */
class SpotifyTrackTest {
    private val id = "6UelLqGlWMcVH1E5c4H7lY"
    private val gid = "e2f0e2c843e444b39cedd17c5dde0916"

    private fun read(answer: String) = TrackCatalog.readTrackMetadata(id, Json.parseToJsonElement(answer).jsonObject)

    @Test
    fun aTrackComesWithItsPlaceOnTheAlbumDateAndIsrc() {
        val artist = """{"gid":"dde5e438522b490098c4a6703851e365","name":"Harry Styles"}"""
        val track = read("""{"gid":"$gid","name":"Watermelon Sugar","artist":[$artist],"number":2,"disc_number":1,
            "duration":173991,"popularity":85,"external_id":[{"type":"other","id":"x"},{"type":"isrc","id":"USSM11912587"}],
            "album":{"gid":"f7f9534250a44cb68852b6794c0b6189","name":"Fine Line","artist":[$artist],"type":"ALBUM",
            "date":{"year":2019,"month":12,"day":3},"cover_group":{"image":[{"file_id":"ab67","width":300,"height":300}]}}}""")

        assertEquals(listOf(id, "Watermelon Sugar", 173_991, 2, 1, 85, "USSM11912587"),
            listOf(track.id, track.name, track.durationMs, track.trackNumber, track.discNumber, track.popularity, track.isrc))
        assertEquals("6KImCVD70vtIoJWnq6nGn3", track.artists.single().id)
        val album = track.album!!
        assertEquals(listOf("7xV2TzoaVc0ycW7fwBwAml", "Fine Line", "2019-12-03", "album", "https://i.scdn.co/image/ab67"),
            listOf(album.id, album.name, album.releaseDate, album.albumType, album.images.single().url))
        assertEquals("Harry Styles", album.artists.single().name)
    }

    @Test
    fun missingPartsStayEmpty() {
        val track = read("""{"name":"Untitled","album":{"name":"Old","date":{"year":1999}}}""")
        assertEquals("1999", track.album!!.releaseDate)
        assertNull(track.isrc)
        assertNull(track.trackNumber)
        assertEquals(emptyList<Any>(), track.artists)
    }

    @Test
    fun idsAndGidsNameTheSameEntry() {
        assertEquals(gid, SpotifyIds.toGid(id))
        assertEquals(id, SpotifyIds.fromGid(gid))
        assertEquals("0000000000000000000000", SpotifyIds.fromGid(ByteArray(16)))
        assertEquals("0".repeat(32), SpotifyIds.toGid("0".repeat(22)))
        // Too short, a character ids do not have, and a number above sixteen bytes.
        listOf("", "6UelLqGlWMcVH1E5c4H7l-", "Z".repeat(22)).forEach { assertNull(SpotifyIds.toGid(it)) }
        listOf(null, "", "e2f0", "x".repeat(32)).forEach { assertNull(SpotifyIds.fromGid(it)) }
    }
}
