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

package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the reverse order of the sort sheet. */
class PlaylistSortTest {
    private val newest = PlaylistSort(PlaylistSortField.ADDED, descending = true)
    private val oldest = PlaylistSort(PlaylistSortField.ADDED, descending = false)

    @Test
    fun theSheetStaysOpenWhileOnlyTheDirectionTurns() {
        assertTrue(sortSheetStays(newest, oldest))
        assertTrue(sortSheetStays(oldest, newest))
        assertFalse(sortSheetStays(newest, newest))
        assertFalse(sortSheetStays(newest, PlaylistSort(PlaylistSortField.TITLE)))
    }

    @Test
    fun theDirectionSaysWhichSongsComeLast() {
        assertEquals("Newest first", newest.directionText())
        assertEquals("Oldest first", oldest.directionText())
    }

    private fun songs(vararg added: Long?) = added.mapIndexed { i, at ->
        com.music.spotui.data.entity.SongsModel(i, "Song $i", "Album", "Artist", "", "", spotifyTrackId = "$i", addedAt = at)
    }

    private fun ids(songs: List<com.music.spotui.data.entity.SongsModel>) = songs.map { it.id }

    @Test
    fun likedSongsTurnAroundWithAndWithoutDates() {
        for (list in listOf(songs(null, null, null), songs(null, 30L, 20L), songs(30L, 20L, 10L), songs(30L, null, null))) {
            assertEquals(listOf(0, 1, 2), ids(sortPlaylistSongs(list, newest, newestFirst = true)))
            assertEquals(listOf(2, 1, 0), ids(sortPlaylistSongs(list, oldest, newestFirst = true)))
        }
    }

    @Test
    fun aPlaylistTurnsAroundWhenNoDateTellsItsSongsApart() {
        for (list in listOf(songs(null, null, null), songs(5L, 5L, 5L))) {
            assertEquals(listOf(0, 1, 2), ids(sortPlaylistSongs(list, newest)))
            assertEquals(listOf(2, 1, 0), ids(sortPlaylistSongs(list, oldest)))
        }
        assertEquals(listOf(1, 2, 0), ids(sortPlaylistSongs(songs(1L, 3L, 2L), newest)))
        assertEquals(listOf(0, 2, 1), ids(sortPlaylistSongs(songs(1L, 3L, 2L), oldest)))
        assertEquals(listOf(0, 2, 1), ids(sortPlaylistSongs(songs(1L, null, 2L), oldest)))
        assertTrue(sortPlaylistSongs(emptyList(), oldest).isEmpty())
    }
}
