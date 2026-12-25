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

    @Test
    fun aSongAnotherDeviceWentToMovesUpAndTheOrderIsKept() {
        val list = songs(12)
        LocalShuffle.set("shuffle")
        start(list, 3)
        val before = ids()
        val at = state.songIndex.value
        assertEquals(at + 1, LocalShuffle.moveUp(state, at, at + 6))
        val expected = before.toMutableList().apply { add(at + 1, removeAt(at + 6)) }
        assertEquals(expected, ids())
        val song = state.queue.value[at + 1]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, at + 1, song.album)
        assertEquals("the queue is not shuffled again", expected, ids())
        assertEquals(at + 1, state.songIndex.value)
        LocalShuffle.set("off")
        assertEquals("the list's own order comes back", list.map { it.id }, ids())
        assertEquals("nothing moves while shuffle is off", 9, LocalShuffle.moveUp(state, 4, 9))
        assertEquals(list.map { it.id }, ids())
    }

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
        // The song that plays already would go on instead.
        if (state.songId.value == 7150) next()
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
    fun aPickedRowStartsANewShuffleEvenWhereTheOldOneHadThatSong() {
        LocalShuffle.set("shuffle")
        val list = songs(12)
        // Shuffles until a row away from the current one holds the same song in both orders.
        var row = -1
        while (row < 0) {
            start(list, 0)
            LocalShuffle.reshuffle()
            row = (2..10).firstOrNull { ids()[it] == list[it].id } ?: -1
        }

        start(list, row)

        assertEquals(list[row].id, state.songId.value)
        assertEquals(0, state.songIndex.value)
        assertEquals(list.map { it.id }.toSet(), ids().toSet())
    }

    @Test
    fun theNextSongKeepsTheShuffleEvenWhereTheListHasItToo() {
        LocalShuffle.set("shuffle")
        val list = songs(12)
        do {
            start(list, 0)
            LocalShuffle.reshuffle()
        } while (ids()[1] != list[1].id)
        // Play or pause on the list's page sends the list again.
        state.replaceQueueByUser(list)
        val before = ids()

        next()

        assertEquals(1, state.songIndex.value)
        assertEquals(before, ids())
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
    fun aRandomStartStopsAtTheFirstRowThatPlays() {
        LocalShuffle.set("shuffle")
        val list = songs(3_000)
        var lookups = 0
        // Offline mode: every second song has a copy on the phone.
        PlaybackTransitionGuard.installOfflineChecks(offline = { true }, completeCopy = { false })
        PlaybackTransitionGuard.installSavedCopyCheck { lookups++; it.id % 2 == 0 }
        try {
            for (seed in 1..20) {
                val start = PlaybackTransitionGuard.startIndex(list, true, kotlin.random.Random(seed))
                assertEquals(0, list[start].id % 2)
            }
            assertTrue("$lookups lookups for 20 starts", lookups < 200)
            PlaybackTransitionGuard.installSavedCopyCheck { false }
            assertEquals(-1, PlaybackTransitionGuard.startIndex(list, true))
        } finally {
            PlaybackTransitionGuard.installOfflineChecks(offline = { false }, completeCopy = { false })
            PlaybackTransitionGuard.installSavedCopyCheck { false }
        }
    }

    /** A list that counts how often its rows are read. */
    private class CountedList(private val rows: List<SongsModel>) : AbstractList<SongsModel>() {
        var reads = 0
        override val size get() = rows.size
        override fun get(index: Int) = rows[index].also { reads++ }
    }

    @Test
    fun shufflingAListByOneArtistReadsEachSongOnlyAFewTimes() {
        val rows = CountedList(songs(1_000).map { it.copy(singer = "One Artist") })
        val mixed = LocalShuffle.mixed(rows, 0)
        val reads = rows.reads
        assertEquals(rows.toSet(), mixed.toSet())
        assertTrue("$reads reads", reads <= 3 * rows.size)
    }

    @Test
    fun shufflingKeepsSongsByOneArtistApartWhereTheListAllowsIt() {
        val rows = songs(300).mapIndexed { i, song -> song.copy(singer = if (i % 3 == 0) "A, B" else "Artist ${i % 7}") }
        val mixed = LocalShuffle.mixed(rows, 1).map { it.singer.substringBefore(',') }
        assertEquals(300, mixed.size)
        // A plain shuffle of this list leaves about 50 such neighbours and never fewer than 29.
        assertTrue(mixed.zipWithNext().count { (a, b) -> a == b } < 20)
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
        val queue: List<SongsModel> = songs(40)
        assertNull(LocalShuffle.mergeKeepingOrder(queue, 3, songs(40, first = 100), 7003, java.util.Random(1)))
    }

    @Test
    fun songsRemovedFromTheListLeaveTheShuffledOrder() {
        val queue: List<SongsModel> = songs(10).reversed()
        val list: List<SongsModel> = songs(10).filter { it.id != 7005 && it.id != 7001 }
        val merge = LocalShuffle.mergeKeepingOrder(queue, 2, list, 7007, java.util.Random(1))!!
        assertEquals(listOf(7009, 7008, 7007, 7006, 7004, 7003, 7002, 7000), merge.list.map { it.id })
        assertEquals(2, merge.index)
    }

    /** The TV and Now Playing read the mode from there: it still said "off" after a list was started shuffled. */
    @Test
    fun aListStartedShuffledOrInOrderShowsItsMode() {
        state.startShuffled(songs(5))
        assertEquals("shuffle", ShuffleModeState.wire.value)
        state.startOrdered(songs(5))
        assertEquals("off", ShuffleModeState.wire.value)
    }

    @Test
    fun tenThousandSongsByOneArtistAreShuffledAtOnce() {
        // The names are separate texts, as they are after a list was read, so each comparison reads both.
        val list = songs(10_000).map { it.copy(singer = String("Various Artists of a long list".toCharArray())) }
        LocalShuffle.mixed(list, list[0].id)
        val started = System.nanoTime()
        val mixed = LocalShuffle.mixed(list, list[0].id)
        val took = (System.nanoTime() - started) / 1_000_000
        assertEquals(list.size, mixed.size)
        assertTrue("$took ms", took < 100)
    }
}
