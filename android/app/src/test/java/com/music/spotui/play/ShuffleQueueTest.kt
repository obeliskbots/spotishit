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
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks shuffled playback of a long list through the calls the list screens make: Play with
 * shuffle on, play or pause on the list that is playing, a row picked from it, rows that load
 * after playback started, and Shuffle again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuffleQueueTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        // The session writer saves through MyApplication.instance; the test context stands behind it.
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        // The shuffle mode is process-wide; later tests expect it off.
        LocalShuffle.set("off")
        SongPlayer.unbindState(state)
    }

    private fun songs(count: Int, first: Int = 0) = List(count) { n ->
        val i = first + n
        SongsModel(
            id = 7000 + i,
            title = "Shuffle queue test $i",
            album = "Album",
            singer = "Artist ${i % 41}",
            coverUri = "",
            url = "spotify:track:shufflequeue$i",
            durationMs = 200_000,
        )
    }

    private fun ids() = state.queue.value.map { it.id }

    /** Starts [list] from its row [index], as a list screen does. */
    private fun start(list: List<SongsModel>, index: Int) {
        state.replaceQueueByUser(list)
        val song = list[index]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "")
    }

    /** Moves to the next song of the queue, as the player does when a song ends. */
    private fun next() {
        val selection = PlaybackTransitionGuard.adjacent(state.queue.value, state.songId.value, state.songIndex.value, true)!!
        state.updateSongState("", selection.song.title, selection.song.singer, true, selection.song.id, selection.index, "")
    }

    @Test
    fun playOrPauseOnThePlayingListKeepsTheShuffledOrder() {
        LocalShuffle.set("shuffle")
        val list = songs(300)
        start(list, 0)
        repeat(5) { next() }
        val order = ids()
        val index = state.songIndex.value
        val expectedNext = order[index + 1]

        // The header's play or pause sends the whole list again.
        state.replaceQueueByUser(list)

        assertEquals(order, ids())
        assertEquals(index, state.songIndex.value)
        next()
        assertEquals(expectedNext, state.songId.value)
        assertEquals(index + 1, state.songIndex.value)
    }

    @Test
    fun rowsLoadedAfterTheStartAreMixedIntoTheSongsStillToCome() {
        LocalShuffle.set("shuffle")
        val full = songs(300)
        val firstPage = full.take(50)
        start(firstPage, 0)
        repeat(3) { next() }
        val played = ids().take(state.songIndex.value + 1)

        assertTrue(state.followLoadedList(full))

        val queue = ids()
        assertEquals(300, queue.size)
        assertEquals(full.map { it.id }.toSet(), queue.toSet())
        assertEquals(played, queue.take(played.size))
        assertEquals(played.last(), state.songId.value)
        assertEquals(played.size - 1, state.songIndex.value)
        // The 250 new songs are spread among the songs to come, not appended in list order.
        val upcoming = queue.drop(played.size)
        assertNotEquals(full.drop(50).map { it.id }, upcoming.takeLast(250))
        assertTrue(upcoming.take(47).any { it >= 7050 })
    }

    @Test
    fun aRowPickedFromTheListStartsANewShuffleWithThatSong() {
        LocalShuffle.set("shuffle")
        val list = songs(300)
        start(list, 0)
        repeat(4) { next() }
        val before = ids()

        start(list, 150)

        assertEquals(7150, state.songId.value)
        assertEquals(0, state.songIndex.value)
        assertEquals(7150, ids().first())
        assertEquals(300, ids().size)
        assertEquals(list.map { it.id }.toSet(), ids().toSet())
        assertNotEquals(before, ids())
    }

    @Test
    fun shuffleAgainKeepsTheCurrentSongAndReordersTheRest() {
        LocalShuffle.set("shuffle")
        val list = songs(300)
        start(list, 0)
        repeat(10) { next() }
        val current = state.songId.value
        val before = ids()

        assertTrue(LocalShuffle.reshuffle())

        assertEquals(current, state.songId.value)
        assertEquals(current, ids()[state.songIndex.value])
        assertEquals(list.map { it.id }.toSet(), ids().toSet())
        assertNotEquals(before, ids())
    }

    @Test
    fun shuffleAgainDoesNothingWithShuffleOff() {
        start(songs(20), 0)
        assertFalse(LocalShuffle.reshuffle())
        assertEquals(songs(20).map { it.id }, ids())
    }

    @Test
    fun playStartsAtARandomRowOnlyWhileShuffleIsOn() {
        val list = songs(300)
        assertEquals(0, PlaybackTransitionGuard.startIndex(list, false))
        LocalShuffle.set("shuffle")
        val starts = (1..20).map { PlaybackTransitionGuard.startIndex(list, false, kotlin.random.Random(it)) }
        assertTrue(starts.all { it in list.indices })
        assertTrue(starts.toSet().size > 10)
    }

    @Test
    fun withShuffleOffRowsLoadedLaterExtendTheQueueInOrder() {
        val full = songs(120)
        start(full.take(50), 0)
        repeat(2) { next() }

        assertTrue(state.followLoadedList(full))

        assertEquals(full.map { it.id }, ids())
        assertEquals(7002, state.songId.value)
        assertEquals(2, state.songIndex.value)
    }

    @Test
    fun aListStartedMeanwhileIsNotExtended() {
        val full = songs(120)
        start(full.take(50), 0)
        val other = songs(10, first = 500)
        start(other, 0)

        assertFalse(state.followLoadedList(full))
        assertEquals(other.map { it.id }, ids())
    }

    @Test
    fun anotherListIsNotMergedIntoTheShuffledOne() {
        val queue: List<Any> = songs(40)
        assertNull(LocalShuffle.mergeKeepingOrder(queue, 3, songs(40, first = 100), 7003, java.util.Random(1)))
    }

    @Test
    fun songsRemovedFromTheListLeaveTheShuffledOrder() {
        val queue: List<Any> = songs(10).reversed()
        val list: List<Any> = songs(10).filter { it.id != 7005 && it.id != 7001 }
        val merge = LocalShuffle.mergeKeepingOrder(queue, 2, list, 7007, java.util.Random(1))!!
        assertEquals(listOf(7009, 7008, 7007, 7006, 7004, 7003, 7002, 7000), merge.list.map { (it as SongsModel).id })
        assertEquals(2, merge.index)
    }
}
