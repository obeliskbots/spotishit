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

import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.preview.ReelTaste
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which songs and playlists are proposed at the end of a playlist, and in which order. */
class SongRankingTest {
    private fun song(id: String, artist: String, title: String = "Song $id", explicit: Boolean = false) =
        AddCandidate(id, title, artist, "cover", 180_000, explicit)

    private fun order(
        vararg lists: List<AddCandidate>,
        exclude: Set<String> = emptySet(),
        present: List<Pair<String, String>> = emptyList(),
        artists: List<String> = emptyList(),
        taste: ReelTaste = ReelTaste.None,
    ) = SongRanking.order(lists.map { SongRanking.Source(it, 1.0) }, exclude, present, artists, taste).map { it.id }

    @Test
    fun withoutAnythingKnownTheSourcesOrderCounts() {
        assertEquals(listOf("a", "b", "c"), order(listOf(song("a", "A"), song("b", "B"), song("c", "C"))))
    }

    @Test
    fun aSongSeveralSourcesNameComesFirst() {
        assertEquals("c", order(listOf(song("a", "A"), song("c", "C")), listOf(song("b", "B"), song("c", "C"))).first())
    }

    @Test
    fun songsAndVersionsThePlaylistHoldsAreLeftOut() {
        val proposals = listOf(
            song("held", "A"),
            song("again", "B, C", title = "Mood (Sped Up)"),
            song("other", "D", title = "Mood"),
        )
        assertEquals(listOf("other"), order(proposals, exclude = setOf("held"), present = listOf("Mood" to "B")))
    }

    @Test
    fun theListenersTasteAndThePlaylistsArtistsMoveSongsForward() {
        val proposals = listOf(song("a", "A"), song("b", "B"), song("liked", "Fan Favourite"), song("d", "D"))
        val taste = object : ReelTaste {
            override fun artistAffinity(artist: String) = if (artist == "Fan Favourite") 1.0 else 0.0
        }
        assertEquals("liked", order(proposals, taste = taste).first())
        assertEquals("d", order(proposals, artists = listOf("D", "D", "B")).first())
    }

    @Test
    fun songsTurnedDownAndUnwantedExplicitSongsAreLeftOut() {
        val taste = object : ReelTaste {
            override fun banned(id: String) = id == "no"
            override fun explicitOk() = false
        }
        assertEquals(listOf("yes"), order(listOf(song("no", "A"), song("rude", "B", explicit = true), song("yes", "C")), taste = taste))
    }

    @Test
    fun noArtistAppearsTwiceAmongTheSongsShownTogether() {
        val proposals = ('A'..'F').flatMap { artist -> (1..3).map { song("$artist$it", "$artist") } }
        val shown = SongRanking.order(listOf(SongRanking.Source(proposals, 1.0)), emptySet(), emptyList(), emptyList(), ReelTaste.None)
        shown.chunked(SongRanking.SHOWN).forEach { rows -> assertEquals(rows.size, rows.map { it.artists }.distinct().size) }
        assertEquals(proposals.size, shown.size)
    }

    @Test
    fun theSongsOfFewArtistsTakeTurns() {
        val proposals = (1..3).map { song("a$it", "A") } + (1..3).map { song("b$it", "B") }
        assertEquals(listOf("a1", "b1", "a2", "b2", "a3", "b3"), order(proposals))
    }

    @Test
    fun playlistsThatNameLikedArtistsMoveForward() {
        val playlists = listOf(
            SimilarPlaylist("1", "One", "With Ana, Ben and more", "cover"),
            SimilarPlaylist("2", "Two", "Fresh songs every week.", "cover"),
            SimilarPlaylist("3", "Three", "Cleo, Dana and more", "cover"),
            SimilarPlaylist("4", "No picture", "", ""),
        )
        val taste = object : ReelTaste {
            override fun artistAffinity(artist: String) = if (artist.trim() == "Cleo") 1.0 else 0.0
        }
        val further = listOf(playlists[0], SimilarPlaylist("5", "Five", "With Cleo", "cover"), SimilarPlaylist("6", "Six", "", "cover"))
        assertEquals(listOf("1", "2", "3", "5", "6"), SimilarPlaylists.order(playlists, further, ReelTaste.None).map { it.id })
        assertEquals(listOf("3", "5", "1", "2", "6"), SimilarPlaylists.order(playlists, further, taste).map { it.id })
    }
}
