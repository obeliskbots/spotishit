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
package com.music.spotui.playlistedit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaylistReorderTest {
    private val songs = listOf("a", "b", "c", "d", "e", "f")

    @Test
    fun oneDragDownIsOneMove() {
        val wanted = PlaylistReorder.moved(songs, 1, 4)
        assertEquals(listOf("a", "c", "d", "e", "b", "f"), wanted)
        val moves = PlaylistReorder.moves(songs, wanted)
        assertEquals(listOf(PlaylistReorder.Move("b", "f")), moves)
        assertEquals(wanted, PlaylistReorder.apply(songs, moves))
    }

    @Test
    fun oneDragUpIsOneMove() {
        val wanted = PlaylistReorder.moved(songs, 5, 0)
        val moves = PlaylistReorder.moves(songs, wanted)
        assertEquals(listOf(PlaylistReorder.Move("f", "a")), moves)
        assertEquals(wanted, PlaylistReorder.apply(songs, moves))
    }

    @Test
    fun movingToTheEndUsesTheBottom() {
        val wanted = PlaylistReorder.moved(songs, 0, 5)
        val moves = PlaylistReorder.moves(songs, wanted)
        assertEquals(listOf(PlaylistReorder.Move("a", null)), moves)
        assertEquals(wanted, PlaylistReorder.apply(songs, moves))
    }

    @Test
    fun noChangeAndMismatchedListsGiveNoMoves() {
        assertTrue(PlaylistReorder.moves(songs, songs).isEmpty())
        assertTrue(PlaylistReorder.moves(songs, songs.drop(1)).isEmpty())
        assertTrue(PlaylistReorder.moves(songs, songs.dropLast(1) + "z").isEmpty())
    }

    @Test
    fun anyShuffleIsReachedWithFewMoves() {
        val random = Random(7)
        repeat(300) {
            val size = random.nextInt(2, 40)
            val original = (0 until size).map { "s$it" }
            val wanted = original.shuffled(random)
            val moves = PlaylistReorder.moves(original, wanted)
            assertEquals(wanted, PlaylistReorder.apply(original, moves))
            val kept = PlaylistReorder.longestRising(wanted.map { original.indexOf(it) }).size
            assertEquals(size - kept, moves.size)
        }
    }
}
