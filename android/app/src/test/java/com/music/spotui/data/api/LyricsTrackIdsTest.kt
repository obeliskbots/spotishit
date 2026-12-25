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

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks that songs of a queue are found by title and artist, whenever their keys are made. */
class LyricsTrackIdsTest {
    private fun song(title: String, singer: String = "Ada, Grace", id: String = "id-$title") =
        SongsModel(id = 1, title = title, album = "", singer = singer, coverUri = "", url = "", spotifyTrackId = id)

    @Test
    fun songsOfTheQueuesSetLastAreFound() {
        val queue = mutableListOf(song("First - 2011 Remaster"), song("Second (feat. Alan) [Live]"), song("No id", id = ""), song("Again", id = "old"))
        LyricsApi.registerTracks(queue)
        // What happens to the list afterwards makes no difference.
        queue.clear()
        LyricsApi.registerTracks(listOf(song("Third"), song("Again", id = "new")))

        assertEquals("id-First - 2011 Remaster", LyricsApi.trackId("First", "Ada"))
        assertEquals("id-Second (feat. Alan) [Live]", LyricsApi.trackId("second", "ADA"))
        assertEquals("id-Third", LyricsApi.trackId("Third (Remastered)", "Ada, Someone"))
        assertEquals("the queue set last counts", "new", LyricsApi.trackId("Again", "Ada"))
        assertNull(LyricsApi.trackId("No id", "Ada"))
        assertNull(LyricsApi.trackId("Third", "Grace"))
    }

    @Test
    fun theNewestSongsStay() {
        LyricsApi.registerTracks(listOf(song("Of an old queue")))
        LyricsApi.registerTracks((1..300).map { song("Song $it") })

        assertNull(LyricsApi.trackId("Of an old queue", "Ada"))
        assertNull(LyricsApi.trackId("Song 44", "Ada"))
        assertEquals("id-Song 45", LyricsApi.trackId("Song 45", "Ada"))
        assertEquals("id-Song 300", LyricsApi.trackId("Song 300", "Ada"))

        // A song added to a queue that was looked through already is found as well.
        LyricsApi.registerTracks(listOf(song("Added")))
        assertEquals("id-Added", LyricsApi.trackId("Added", "Ada"))
    }
}
