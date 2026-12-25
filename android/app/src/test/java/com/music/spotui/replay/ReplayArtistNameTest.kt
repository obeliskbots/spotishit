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
package com.music.spotui.replay

import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.NameEntry
import com.music.spotui.replay.stats.RankedSong
import com.music.spotui.replay.ui.year.ReplayYear
import java.time.YearMonth
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** Artists whose name holds a comma or an "&" are one artist, with their whole name. */
class ReplayArtistNameTest {
    private val trackId = "0ddddddddddddddddddddd"
    private val month = YearMonth.of(2026, 12)

    private fun filedUnder(song: Song): String? {
        val bucket = ListeningStats.OpenBucket.empty(month)
        return bucket.add(song, month.atDay(3).atStartOfDay(ZoneOffset.UTC), 5_000, false)
    }

    private fun song(id: String, artist: String, lead: String? = null) =
        Song(videoId = id, title = "Song", artist = artist, thumbnailUrl = null, leadArtist = lead)

    @Test
    fun theCatalogsOwnNameWins() {
        assertEquals("Tyler, The Creator", filedUnder(song(trackId, "Tyler, The Creator, Kali Uchis", lead = "Tyler, The Creator")))
    }

    @Test
    fun anAmpersandInACatalogCreditBelongsToTheName() {
        assertEquals("Mumford & Sons", filedUnder(song(trackId, "Mumford & Sons, Baaba Maal")))
        assertEquals("Cheema Y", filedUnder(song("content://media/1", "Cheema Y & Gur Sidhu")))
    }

    @Test
    fun rowsFiledUnderTheFirstPartOfANameFoldIntoIt() {
        val folded = ListeningStats.foldArtists(
            listOf(
                NameEntry(name = "Tyler", ms = 1_000, plays = 1),
                NameEntry(name = "Tyler, The Creator", id = "tyler", ms = 5_000, plays = 2),
                NameEntry(name = "Mumford", id = "mumford", ms = 2_000, plays = 1),
                NameEntry(name = "Mumford & Sons", id = "mumford", ms = 3_000, plays = 1),
                NameEntry(name = "Simon", id = "someone else", ms = 700, plays = 1),
                NameEntry(name = "Simon & Garfunkel", id = "simon", ms = 900, plays = 1),
            ),
        ).associate { it.name to it.ms }
        assertEquals(
            mapOf("Tyler, The Creator" to 6_000L, "Mumford & Sons" to 5_000L, "Simon" to 700L, "Simon & Garfunkel" to 900L),
            folded,
        )
    }

    @Test
    fun theTopSongOfSuchAnArtistIsFound() {
        val top = song(trackId, "Tyler, The Creator, Kali Uchis")
        val songs = listOf(RankedSong(top, 1, 1))
        assertEquals(top, ReplayYear.topSongBy(songs, "Tyler, The Creator", emptySet()))
    }
}
