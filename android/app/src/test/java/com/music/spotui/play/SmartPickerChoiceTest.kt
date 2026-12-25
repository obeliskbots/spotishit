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

package com.music.spotui.play

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Astra review L11: Smart Shuffle requests its picks for one list choice. When the listener
 * chooses a list again before the picks arrive (here a list that is still loading, which leaves
 * the queue, the song and its row unchanged), the picks are dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPickerChoiceTest {

    private val modeField = LocalShuffle::class.java.getDeclaredField("mode").apply { isAccessible = true }
    private var previousMode = -1

    @Before
    fun setUp() {
        previousMode = modeField.getInt(null)
        modeField.setInt(null, 2)
    }

    @After
    fun tearDown() {
        modeField.setInt(null, previousMode)
        LocalShuffle.adopt(null)
    }

    @Test
    fun picksForAnOlderListChoiceAreDropped() {
        val state = shuffled()
        val queue = LocalShuffle.queue(state)
        val choice = state.latestUserChoice()
        state.noteUserChoice()

        SmartPicker.insert(state, queue, 1, rowOfSong1(state), choice, listOf(pick(98)))

        assertEquals(5, state.queue.value.size)
    }

    @Test
    fun picksForTheCurrentListChoiceAreInserted() {
        val state = shuffled()
        val queue = LocalShuffle.queue(state)
        val choice = state.latestUserChoice()

        SmartPicker.insert(state, queue, 1, rowOfSong1(state), choice, listOf(pick(99)))

        assertEquals(6, state.queue.value.size)
    }

    /** The row of the selected song. Smart Shuffle may have shuffled the list before the picks arrive. */
    private fun rowOfSong1(state: CurrentSongState) = LocalShuffle.indexFor(state, LocalShuffle.queue(state), 1)

    private fun shuffled(): CurrentSongState {
        val state = CurrentSongState()
        val list = List(5) { song(it + 1) }
        state.replaceQueueByUser(list)
        state.updateSongState(list[0].coverUri, list[0].title, list[0].singer, false, list[0].id, 0, list[0].album)
        LocalShuffle.adopt(LocalShuffle.queue(state))
        return state
    }

    // Each test uses its own pick, because SmartPicker remembers the picks it has inserted.
    private fun pick(id: Int) = SmartPicker.Candidate().apply {
        song = Song.of(song(id))
        score = 1.0
    }

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Smart pick test $id",
        album = "Album",
        singer = "Artist $id",
        // A cover keeps the test away from the artwork lookup, which needs the running application.
        coverUri = "https://example.invalid/cover$id.jpg",
        url = "spotify:track:smartpick$id",
        durationMs = 200_000,
    )

    /** A lost connection gives no songs either; the pause of ten minutes after it left Smart Shuffle without picks. */
    @Test
    fun anEmptyAnswerIsNotKept() {
        val pools = SmartPicker::class.java.getDeclaredField("POOLS").apply { isAccessible = true }.get(null) as Map<*, *>
        val repository = ListEnd.repository
        ListEnd.repository = null
        try {
            assertEquals(0, SmartPicker.radio("seed without an answer").size)
        } finally {
            ListEnd.repository = repository
        }
        assertFalse(pools.containsKey("seed without an answer"))
    }

    @Test
    fun picksOfARestoredQueueLeaveWithSmartShuffle() {
        val state = CurrentSongState()
        val own = List(4) { song(it + 1) }
        val pick = song(97).copy(spotifyTrackId = "restoredpick0000000097")
        SongPlayer.bindState(state)
        try {
            state.restoreQueue(own.take(2) + pick + own.drop(2), null, true, TrackRepeat.OFF, fromSavedSession = true, details = QueueDetails(before = own))
            state.updateSongState(own[0].coverUri, own[0].title, own[0].singer, false, own[0].id, 0, own[0].album)
            LocalShuffle.set("off")
            assertEquals(own.map { it.id }, state.queue.value.map { it.id })
        } finally {
            SongPlayer.unbindState(state)
        }
    }
}
