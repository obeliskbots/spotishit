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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A value holder with the `getValue` accessor that [PlaybackQueue] reads by reflection. */
class QueueTestHolder(var value: Any?)

/**
 * The parts of `CurrentSongState` that [PlaybackQueue] reads and writes by reflection. A
 * metadata patch replaces the list in place, like `CurrentSongState.updateMissingCover`.
 */
class QueueTestState(songs: List<SongsModel>, index: Int) {
    private val queue = QueueTestHolder(songs)
    private val songId = QueueTestHolder(songs[index].id)
    private val songIndex = QueueTestHolder(index)
    private val context = QueueTestHolder(null)

    fun getQueue() = queue
    fun getSongId() = songId
    fun getSongIndex() = songIndex
    fun getSpotifyPlaybackContext() = context

    fun updateQueue(songs: List<*>, playbackContext: Any?) {
        queue.value = songs
        context.value = playbackContext
    }

    @Suppress("UNCHECKED_CAST")
    fun songs(): List<SongsModel> = queue.value as List<SongsModel>

    /** Fills a blank cover of [id], as the artwork lookup does, and reports it to the queue. */
    fun patchCover(id: Int, cover: String) {
        val before = songs()
        val after = before.map { if (it.id == id) it.copy(coverUri = cover) else it }
        queue.value = after
        PlaybackQueue.replacedList(this, before, after)
    }
}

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

    @Test
    fun patchedHandAddedSongIsNotDuplicatedAndClearQueueRemovesIt() {
        val a = song(1)
        val b = song(2)
        val x = song(9)
        val state = QueueTestState(listOf(a, b), 0)
        PlaybackQueue.enqueue(state, x)
        assertEquals(listOf(1, 9, 2), state.songs().map { it.id })

        state.patchCover(9, "https://example.invalid/cover-x.jpg")
        // The next change to the queue rebuilds it from the session; X stays once.
        val y = song(10)
        PlaybackQueue.enqueue(state, y)
        assertEquals(listOf(1, 9, 10, 2), state.songs().map { it.id })
        assertEquals("https://example.invalid/cover-x.jpg", state.songs()[1].coverUri)

        PlaybackQueue.clearManual(state)
        assertEquals(listOf(1, 2), state.songs().map { it.id })
    }

    @Test
    fun patchedListSongKeepsItsMetadataAfterClearQueue() {
        val a = song(1)
        val b = song(2)
        val x = song(9)
        val state = QueueTestState(listOf(a, b), 0)
        PlaybackQueue.enqueue(state, x)

        state.patchCover(2, "https://example.invalid/cover-b.jpg")
        PlaybackQueue.clearManual(state)
        assertEquals(listOf(1, 2), state.songs().map { it.id })
        assertEquals("https://example.invalid/cover-b.jpg", state.songs()[1].coverUri)
    }

    /**
     * The player's own state class is read with direct calls rather than by name; a hand-added
     * song lands after the current one and is reported by the snapshot.
     */
    @Test
    fun handAddedSongOnTheAppStateIsQueuedAndReported() {
        // A new state starts at song id 0, index 0, so song 0 is the current one.
        val a = song(0)
        val b = song(2)
        val x = song(9)
        val state = com.music.spotui.di.CurrentSongState()
        state.updateQueue(listOf(a, b))
        assertTrue(PlaybackQueue.enqueue(state, x))
        assertEquals(listOf(0, 9, 2), state.queue.value.map { it.id })

        val snapshot = PlaybackQueue.snapshot(state)
        assertEquals(listOf(9), snapshot.pending.map { (it.song as SongsModel).id })
        assertEquals(0, (snapshot.current as SongsModel).id)

        PlaybackQueue.clearManual(state)
        assertEquals(listOf(0, 2), state.queue.value.map { it.id })
    }
}
