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

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks which downloaded songs answer a search while the phone is offline. */
class OfflineSearchTest {
    private fun song(number: Int, title: String, singer: String, album: String, id: String = "$number".padStart(22, '0')) =
        SongsModel(number, title, album, singer, "https://covers/$number", "query $number", id, true, 180_000 + number)

    private val songs = listOf(
        song(1, "Déjà vu", "Beyoncé", "B'Day"),
        song(2, "Halo", "Beyoncé", "I Am"),
        song(3, "Halo", "Texas", "White on Blonde", id = "no catalogue id"),
    )

    @Test
    fun everyWordHasToOccurInTitleArtistOrAlbumWithoutRegardToAccents() {
        assertEquals(listOf("Déjà vu"), OfflineSearch.find(songs, "deja BEYONCE", 30).map { it.title })
        assertEquals(listOf("Déjà vu", "Halo"), OfflineSearch.find(songs, "beyonce", 30).map { it.title })
        assertEquals(0, OfflineSearch.find(songs, "beyonce texas", 30).size)
    }

    @Test
    fun songsWithoutACatalogueIdAreLeftOutAndTheListIsLimited() {
        assertEquals(listOf("Beyoncé"), OfflineSearch.find(songs, "halo", 30).map { it.artists })
        assertEquals(1, OfflineSearch.find(songs, "beyonce", 1).size)
    }

    @Test
    fun aHitCarriesTheSongsDetails() {
        val hit = OfflineSearch.find(songs, "halo", 30).single()
        assertEquals("spotify:track:${"2".padStart(22, '0')}", hit.uri)
        assertEquals(listOf("I Am", "https://covers/2", "Downloaded song"), listOf(hit.album, hit.image, hit.kind))
        assertEquals(180_002, hit.durationMs)
        assertEquals(true, hit.explicit)
    }
}
