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

package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongVarietyTest {
    /** The lead artists of the first 30 songs of a station as the service sent it (seed: "Sorry"). */
    private val station = listOf(
        "Dua Lipa", "Gracie Abrams", "DJ Snake", "Zara Larsson", "Justin Bieber", "Drake", "Charlie Puth",
        "Justin Bieber", "Charlie Puth", "Taylor Swift", "Glass Animals", "Tate McRae", "Dua Lipa", "Justin Bieber",
        "OneRepublic", "Dua Lipa", "OneRepublic", "One Direction", "Clean Bandit", "Shawn Mendes", "Justin Bieber",
        "Sabrina Carpenter", "Taylor Swift", "Jennifer Lopez", "Drake", "Dua Lipa", "Justin Bieber", "Harry Styles", "JAY-Z",
    )

    @Test
    fun aStationKeepsItsOrder() = assertEquals(station, spread(station))

    @Test
    fun theTopSongsOfOneArtistAreSpreadAmongTheOthers() {
        // The answer of the last resort: ten songs of the artist, five each of related artists.
        val answer = List(10) { "A" } + List(5) { "B" } + List(5) { "C" }
        val order = spread(answer)
        assertEquals("nothing is left out", answer.sorted(), order.sorted())
        assertTrue(order.toString(), order.zipWithNext().none { (one, next) -> one == next })
    }

    @Test
    fun oneArtistAloneIsKept() = assertEquals(listOf("A", "A", "A"), spread(listOf("A", "A", "A")))

    private fun spread(artists: List<String>) = SongVariety.spread(artists) { it }
}
