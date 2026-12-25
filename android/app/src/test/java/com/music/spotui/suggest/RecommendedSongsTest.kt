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

package com.music.spotui.suggest

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The songs shown under a playlist: "Refresh" brings others, an added song makes room for the next. */
class RecommendedSongsTest {
    private fun song(id: String) = AddCandidate(id, "Song $id", "Artist $id", "cover", 180_000, false)

    private val playlist = RecommendedSongs.Subject(
        "Mix",
        listOf(SongsModel(id = 1, title = "Held", album = "", singer = "Someone", coverUri = "", url = "", spotifyTrackId = "held")),
    )

    /** A catalogue of [size] songs that answers with at most [page] of those not offered yet. */
    private class Catalogue(size: Int, val page: Int) {
        val songs = (1..size).map { "s$it" }
        var reads = 0
        var broken = false
    }

    private fun Catalogue.recommendations() = RecommendedSongs { _, offered, _ ->
        reads++
        if (broken) Result.failure(IllegalStateException("offline")) else Result.success(songs.filter { it !in offered }.take(page).map(::song))
    }

    private fun RecommendedSongs.ids() = rows.map { it.id }

    @Test
    fun everyRefreshShowsSongsNotShownBefore() = runBlocking {
        val shown = Catalogue(80, 16).recommendations()
        shown.fill(playlist)
        val seen = LinkedHashSet(shown.ids())
        assertEquals(SongRanking.SHOWN, seen.size)
        repeat(8) {
            shown.refresh(playlist)
            assertEquals(SongRanking.SHOWN, shown.rows.size)
            assertTrue(shown.ids().all(seen::add))
        }
    }

    @Test
    fun aRefreshIsAnsweredFromTheSongsReadAhead() = runBlocking {
        val catalogue = Catalogue(30, 16)
        val shown = catalogue.recommendations()
        shown.fill(playlist)
        shown.refresh(playlist)
        assertEquals(1, catalogue.reads)
    }

    @Test
    fun whenEverySongWasShownTheFirstOnesComeAgain() = runBlocking {
        val shown = Catalogue(8, 16).recommendations()
        shown.fill(playlist)
        repeat(4) {
            val before = shown.ids()
            shown.refresh(playlist)
            assertTrue(shown.rows.isNotEmpty())
            assertTrue(shown.ids() != before)
        }
    }

    @Test
    fun anAddedSongMakesRoomForTheNextAndComesBackWhenItWasRefused() = runBlocking {
        val shown = Catalogue(30, 8).recommendations()
        shown.fill(playlist)
        val added = shown.rows[1]
        val taking = launch(start = CoroutineStart.UNDISPATCHED) { shown.taken(added) }
        assertEquals(listOf("s2"), shown.added.toList())
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6"), shown.ids())
        taking.join()
        assertEquals(emptyList<String>(), shown.added.toList())
        assertEquals(listOf("s1", "s7", "s3", "s4", "s5", "s6"), shown.ids())
        shown.restore(added)
        assertEquals(listOf("s2", "s1", "s7", "s3", "s4", "s5"), shown.ids())
    }

    @Test
    fun aSongRefusedAtOnceKeepsItsPlace() = runBlocking {
        val shown = Catalogue(30, 8).recommendations()
        shown.fill(playlist)
        val taking = launch(start = CoroutineStart.UNDISPATCHED) { shown.taken(shown.rows[1]) }
        shown.restore(shown.rows[1])
        taking.join()
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6"), shown.ids())
    }

    @Test
    fun aSongThatGotIntoThePlaylistInAnotherWayIsReplaced() = runBlocking {
        val shown = Catalogue(30, 8).recommendations()
        shown.fill(playlist)
        val held = playlist.songs + SongsModel(id = 2, title = "Song s2", album = "", singer = "", coverUri = "", url = "", spotifyTrackId = "s2")
        shown.fill(RecommendedSongs.Subject("Mix", held))
        assertEquals(listOf("s1", "s3", "s4", "s5", "s6", "s7"), shown.ids())
    }

    @Test
    fun aFailedReadKeepsTheSongsShown() = runBlocking {
        val catalogue = Catalogue(30, 8)
        val shown = catalogue.recommendations()
        catalogue.broken = true
        shown.fill(playlist)
        assertEquals(SuggestionPhase.FAILED, shown.phase)
        catalogue.broken = false
        shown.refresh(playlist)
        assertEquals(SuggestionPhase.READY, shown.phase)
        catalogue.broken = true
        repeat(4) { shown.refresh(playlist) }
        assertEquals(SuggestionPhase.READY, shown.phase)
        assertEquals(SongRanking.SHOWN, shown.rows.size)
    }

    @Test
    fun aPlaylistNothingIsKnownForSaysSo() = runBlocking {
        val shown = Catalogue(0, 8).recommendations()
        shown.fill(playlist)
        assertEquals(SuggestionPhase.EMPTY, shown.phase)
    }
}
