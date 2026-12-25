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
package com.music.spotui.cache

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that a kept song gives back every detail, and when a song counts as known. */
class KeptSongTest {

    private val id = "3n3Ppam7vgaVa1iaRUc9Lp"
    private val song = SongsModel(
        id = 7, title = "Mr. Brightside", album = "Hot Fuss", singer = "The Killers",
        coverUri = "https://i.scdn.co/image/ab67616d00001e02ccdddd46119a4ff53eaf1f5d",
        url = "spotify:track:$id", spotifyTrackId = id, explicit = true, durationMs = 222_973,
    )

    @Test
    fun everyDetailComesBack() {
        val songs = listOf(
            song,
            song.copy(title = "", album = "", singer = "", coverUri = "", explicit = false, durationMs = -1, id = Int.MIN_VALUE),
            song.copy(title = "\u590F\u65E5\u6F2B\u6B65", album = "F\u00FCr Elise", singer = "\uD83C\uDFB5\u0000\u007F"),
            song.copy(coverUri = song.coverUri.uppercase(), url = "The Killers Mr. Brightside", spotifyPlayable = true),
            song.copy(coverUri = song.coverUri.dropLast(1) + "g", url = "spotify:track:4n3Ppam7vgaVa1iaRUc9Lp", spotifyPlayable = false),
            song.copy(coverUri = "content://media/\u00E9", url = song.url + "?query"),
        )
        for (each in songs) assertEquals(each, KeptSong(each).song(id))
        // The date belongs to the playlist the song was seen in.
        assertEquals(song, KeptSong(song.copy(addedAt = 5L)).song(id))
    }

    @Test
    fun aSongIsKnownUntilItsTitleAddressOrLengthChanges() {
        val kept = KeptSong(song)
        assertTrue(kept.covers(song.copy(album = "Direct Hits", id = 8, addedAt = 5L, durationMs = 0)))
        assertFalse(kept.covers(song.copy(title = "Mr. Brightside 2")))
        assertFalse(kept.covers(song.copy(title = "Mr. Bright")))
        assertFalse(kept.covers(song.copy(title = "Mr. Brightsid\u00E9")))
        assertFalse(kept.covers(song.copy(url = "The Killers")))
        assertFalse(KeptSong(song.copy(durationMs = 0)).covers(song))

        val other = song.copy(title = "Caf\u00E9 del Mar", url = "Energy 52")
        assertTrue(KeptSong(other).covers(other))
        assertFalse(KeptSong(other).covers(song.copy(title = other.title)))
        assertFalse(KeptSong(other).covers(other.copy(url = "Energy 53")))
        assertFalse(KeptSong(other).covers(other.copy(title = "Cafe del Mar")))
    }
}
