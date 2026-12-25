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

package com.music.spotui.stream

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks that a metadata patch (a cover or a length filled in later) keeps the hand-added queue
 * as it was: the added song is not inserted a second time, it carries the patched metadata, and
 * Clear queue removes it completely.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackQueueMetadataTest {

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Queue test $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:queue$id",
        durationMs = 180_000,
    )

    /** A new state starts at song id 0, index 0, so song 0 is the current one. */
    private fun playing(vararg songs: SongsModel) = CurrentSongState().apply { updateQueue(songs.toList()) }

    private fun CurrentSongState.ids() = queue.value.map { it.id }

    @Test
    fun patchedHandAddedSongIsNotDuplicatedAndClearQueueRemovesIt() {
        val a = song(0)
        val b = song(2)
        val x = song(9)
        val state = playing(a, b)
        PlaybackQueue.enqueue(state, x)
        assertEquals(listOf(0, 9, 2), state.ids())

        state.updateMissingCover(9, "", "https://example.invalid/cover-x.jpg")
        // The next change to the queue rebuilds it from the session; X stays once.
        val y = song(10)
        PlaybackQueue.enqueue(state, y)
        assertEquals(listOf(0, 9, 10, 2), state.ids())
        assertEquals("https://example.invalid/cover-x.jpg", state.queue.value[1].coverUri)

        PlaybackQueue.clearManual(state)
        assertEquals(listOf(0, 2), state.ids())
    }

    @Test
    fun coversReadWhileTheSongsPlayAreFilledIn() {
        val withCover = song(2).copy(coverUri = "/covers/own.img")
        val state = playing(song(0), withCover, song(3))

        state.updateMissingCovers(mapOf("spotify:track:queue0" to "/covers/a.img", "spotify:track:queue2" to "/covers/a.img"))
        assertEquals("/covers/a.img", state.coverUri.value)
        assertEquals(listOf("/covers/a.img", "/covers/own.img", ""), state.queue.value.map { it.coverUri })
    }

    @Test
    fun aSongStartedFromAPlaylistKeepsItsOwnAlbum() {
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(song(0), song(1).copy(album = "")))

        state.updateSongState("/covers/a.img", "Song 0", "Singer", false, 0, 0, "My playlist")
        assertEquals("My playlist", state.album.value)
        assertEquals("Album", state.songAlbum.value)
        assertEquals("Album", SongPlayer.metaAlbum)

        // The name of the list is no album, also when the album is not known.
        state.updateSongState("/covers/a.img", "Song 1", "Singer", false, 1, 1, "My playlist")
        assertEquals("", state.songAlbum.value)
    }

    @Test
    fun patchedListSongKeepsItsMetadataAfterClearQueue() {
        val a = song(0)
        val b = song(2)
        val x = song(9)
        val state = playing(a, b)
        PlaybackQueue.enqueue(state, x)

        state.updateMissingCover(2, "", "https://example.invalid/cover-b.jpg")
        PlaybackQueue.clearManual(state)
        assertEquals(listOf(0, 2), state.ids())
        assertEquals("https://example.invalid/cover-b.jpg", state.queue.value[1].coverUri)
    }

    /** A hand-added song lands after the current one and is reported by the snapshot. */
    @Test
    fun handAddedSongIsQueuedAndReported() {
        val x = song(9)
        val state = playing(song(0), song(2))
        assertTrue(PlaybackQueue.enqueue(state, x))
        assertEquals(listOf(0, 9, 2), state.ids())

        val snapshot = PlaybackQueue.snapshot(state)
        assertEquals(listOf(9), snapshot.pending.map { it.song.id })
        assertEquals(0, snapshot.current.id)

        PlaybackQueue.clearManual(state)
        assertEquals(listOf(0, 2), state.ids())
    }
}
