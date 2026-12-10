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

package com.music.spotui.dj

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Checks the familiar share, the spreading of added songs and artist spacing of AI playlists. */
class AiPlaylistBuilderTest {
    private fun pick(id: String, artist: String = "Artist $id", familiar: Boolean = false) =
        AiPick(id, "Song $id", artist, "", "", 180_000, false, familiar, "")

    @Test
    fun familiarShareFollowsTheRequest() {
        assertEquals(12, AiPlaylistBuilder.familiarLimit("put together a workout playlist", 25))
        assertEquals(25, AiPlaylistBuilder.familiarLimit("songs I've had on repeat", 25))
        assertEquals(3, AiPlaylistBuilder.familiarLimit("discover new artists for my run", 25))
        assertEquals(12, AiPlaylistBuilder.familiarLimit("my favourites mixed with new stuff", 25))
    }

    @Test
    fun chosenMixOverridesTheRequestWording() {
        assertEquals(25, AiPlaylistBuilder.familiarLimit("put together a workout playlist", 25, AiMix.FAVOURITES))
        assertEquals(13, AiPlaylistBuilder.familiarLimit("songs I've had on repeat", 25, AiMix.BALANCED))
        assertEquals(3, AiPlaylistBuilder.familiarLimit("songs I've had on repeat", 25, AiMix.DISCOVER))
    }

    @Test
    fun addedSongsAreSpreadThroughTheList() {
        val base = (1..6).map { pick("b$it") }
        val extra = (1..3).map { pick("e$it") }
        val merged = AiPlaylistBuilder.interleave(base, extra).map { it.id }
        assertEquals(9, merged.size)
        assertNotEquals("e1", merged.first())
        assertNotEquals(listOf("e1", "e2", "e3"), merged.takeLast(3))
        assertEquals(base.map { it.id }, merged.filter { it.startsWith("b") })
    }

    @Test
    fun sameArtistIsNotPlayedBackToBack() {
        val list = listOf(pick("1", "A"), pick("2", "A"), pick("3", "B"), pick("4", "C"))
        val spaced = AiPlaylistBuilder.spaceArtists(list).map { it.artist }
        for (i in 1 until spaced.size) assertNotEquals(spaced[i - 1], spaced[i])
    }
}
