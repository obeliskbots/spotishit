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

package com.music.spotui.ui.components

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test

/** A list that only grew is asked about by its new songs, any other change by the whole list. */
class GrowingAnswerTest {
    private val asked = mutableListOf<List<Int>>()
    private val answer = GrowingAnswer()

    private fun song(id: Int) = SongsModel(id = id, title = "Song $id", album = "", singer = "", coverUri = "", url = "")

    /** Even ids are the saved ones. */
    private fun of(songs: List<SongsModel>) = answer.of(songs) { part ->
        asked += part.map { it.id }
        part.map { it.id }.filterTo(HashSet()) { it % 2 == 0 }
    }

    @Test
    fun onlyTheSongsAddedAreAskedAbout() {
        val songs = (1..6).map(::song)
        assertEquals(setOf(2), of(songs.take(3)))
        assertEquals(setOf(2, 4, 6), of(songs))
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5, 6)), asked)
    }

    @Test
    fun anotherChangeAsksAboutTheWholeList() {
        val songs = (1..4).map(::song)
        of(songs)
        assertEquals(setOf(2), of(songs - songs[3]))
        assertEquals(setOf(2, 4), of(listOf(songs[3], songs[1], songs[0])))
        assertEquals(listOf(listOf(1, 2, 3, 4), listOf(1, 2, 3), listOf(4, 2, 1)), asked)
    }
}
