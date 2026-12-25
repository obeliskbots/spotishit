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

package com.music.spotui.wear.playback

import com.music.spotui.wear.NowState
import com.music.spotui.wear.QueueEntry
import com.music.spotui.wear.supersedes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the watch, as the speaker, does with the states the phone publishes. */
class FollowTest {
    private val rows = listOf(4, 5, 6)

    @Test
    fun aLateStateOfTheFinishedSongIsLeftAlone() {
        val late = NowState(row = 4, playing = true, positionMs = 180_000L)
        assertEquals(Follow.NOTHING, follow(late, reported = 4, rows, current = 5, started = true, ended = false))
    }

    @Test
    fun theEndOfTheListStaysSilent() {
        val end = NowState(row = 6, playing = false, positionMs = 0L)
        assertEquals(Follow.NOTHING, follow(end, reported = 6, rows, current = 6, started = true, ended = true))
    }

    @Test
    fun theLastSongPlaysAgainWhenItIsChosen() {
        val chosen = NowState(row = 6, playing = true, positionMs = 0L)
        assertEquals(Follow.RESTART, follow(chosen, reported = 6, rows, current = 6, started = true, ended = true))
    }

    @Test
    fun otherRowsAreMovedToOrLoaded() {
        val next = NowState(row = 5, playing = true)
        assertEquals(Follow.STAY, follow(next, reported = 4, rows, current = 5, started = true, ended = false))
        assertEquals(Follow.MOVE, follow(next, reported = -1, rows, current = 4, started = true, ended = false))
        assertEquals(Follow.LOAD, follow(next, reported = -1, listOf(1), current = 1, started = true, ended = true))
        assertEquals(Follow.LOAD, follow(next, reported = -1, emptyList(), current = null, started = false, ended = false))
    }

    @Test
    fun aNewListTakesThePlaceOfTheOldOne() {
        val old = listOf(entry(0, "a"), entry(1, "b"), entry(2, "c"))
        assertEquals("the same list, seen from its second song", listOf(0, 1, 2), rowsStillHeld(old, old.drop(1) + entry(3, "d")))
        val new = listOf(entry(0, "x"), entry(1, "y"))
        val rows = rowsStillHeld(old, new)
        val pick = NowState(row = 0, playing = true, queue = new)
        assertEquals("a pick from another list", Follow.LOAD, follow(pick, reported = -1, rows, current = rows[0], started = true, ended = false))
    }

    @Test
    fun onlySongsThatMovedInTheQueueAreReplaced() {
        val after = listOf(entry(1, "b"), entry(2, "c"), entry(3, "d"))
        assertEquals(3, nextStillHeld(after, after + entry(4, "e")))
        assertEquals("the third was moved", 1, nextStillHeld(after, listOf(entry(1, "b"), entry(2, "d"), entry(3, "c"))))
        assertEquals("the rest was removed", 1, nextStillHeld(after, after.take(1)))
    }

    @Test
    fun songsWithoutACatalogIdAreToldApartByTheirNames() {
        val own = entry(1, "").copy(title = "Mein Lied")
        assertTrue(own.isStill(own.copy(durationMs = 5L)))
        assertFalse(own.isStill(own.copy(title = "Dein Lied")))
        assertTrue("the title came in another spelling", entry(1, "b").isStill(entry(1, "b").copy(title = "B")))
    }

    private fun entry(row: Int, id: String) = QueueEntry(row, id, "Title $id", "Artist", "Album", 200_000L)

    @Test
    fun aPhoneWhoseClockWasSetBackIsStillHeard() {
        val held = 1_800_000_000_000L
        assertTrue(supersedes(held + 1, held))
        assertFalse("two states that crossed", supersedes(held - 500, held))
        assertTrue("a clock set back by a year", supersedes(held - 31_536_000_000L, held))
    }
}
