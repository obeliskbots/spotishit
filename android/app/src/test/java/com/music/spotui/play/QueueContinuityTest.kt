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
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.dj.DjHook
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.stream.QueueActions
import com.music.spotui.ui.navigation.Routes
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
 * Checks that the songs of a queue stay in it, once each, when shuffle changes while songs were
 * added by hand, moved, or appended by song radio and Autoplay.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QueueContinuityTest {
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
        // A save that is still waiting would go into the storage of the next test.
        drain()
    }

    private fun songs(count: Int, first: Int = 0) = List(count) { n ->
        val i = first + n
        SongsModel(
            id = 7000 + i,
            title = "Queue test $i",
            album = "Album",
            singer = "Artist ${i % 41}",
            coverUri = "",
            url = "spotify:track:queuecontinuity$i",
            durationMs = 200_000,
        )
    }

    private fun ids() = state.queue.value.map { it.id }

    private fun upcoming() = ids().drop(state.songIndex.value + 1)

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
    fun theDjKeepsItsListWhenSongsAreAddedByHand() {
        val list = songs(6)
        start(list, 0)
        DjHook.adopt()

        PlaybackQueue.enqueue(state, songs(1, first = 20).first())
        next()
        assertTrue(DjHook.ownsList())
        // The DJ's next songs go behind its own, not between or over the added ones.
        PlaybackQueue.setList(state, list + songs(2, first = 30), null, PlaybackQueue.row(state), null)
        assertEquals(listOf(0, 20, 1, 2, 3, 4, 5, 30, 31).map { 7000 + it }, ids())
        assertTrue(DjHook.ownsList())

        state.replaceQueueByUser(songs(3))
        assertFalse(DjHook.ownsList())
    }

    @Test
    fun aRadioStartedWithShuffleOnStaysWhenShuffleIsSwitchedOff() {
        LocalShuffle.set("shuffle")
        val station = songs(50)
        start(station.take(1), 0)
        PlaybackQueue.extend(state, station.drop(1))

        LocalShuffle.set("off")

        assertEquals(station.map { it.id }, ids())
        assertEquals(0, state.songIndex.value)
    }

    @Test
    fun aSongOfTheStationKeepsItsPlaceWhenShuffleIsSwitchedOff() {
        LocalShuffle.set("shuffle")
        val station = songs(50)
        start(station.take(1), 0)
        PlaybackQueue.extend(state, station.drop(1))
        repeat(5) { next() }
        val current = state.songId.value

        LocalShuffle.set("off")

        assertEquals(station.map { it.id }, ids())
        assertEquals(current, ids()[state.songIndex.value])
    }

    @Test
    fun aMovedRowDoesNotKeepShuffleFromMixingTheQueue() {
        val list = songs(60)
        start(list, 0)
        assertTrue(QueueActions.moveUpcoming(5, 2))
        val before = ids()

        LocalShuffle.set("shuffle")

        assertNotEquals(before, ids())
        assertEquals(before.toSet(), ids().toSet())
    }

    @Test
    fun aSongAddedByHandDoesNotShuffleTheListAgain() {
        LocalShuffle.set("shuffle")
        start(songs(60), 0)
        repeat(5) { next() }
        val played = ids().take(state.songIndex.value + 1)
        val following = upcoming()
        val added = songs(1, first = 900).first()

        PlaybackQueue.enqueue(state, added)
        assertEquals(listOf(added.id) + following, upcoming())
        next()
        assertEquals(added.id, state.songId.value)
        next()

        assertEquals("the list goes on where it was", following.first(), state.songId.value)
        assertEquals(following.drop(1), upcoming())
        next()
        assertEquals(following.drop(2), upcoming())
        assertTrue(upcoming().none { it in played })
    }

    @Test
    fun songsAddedByHandStayNextWhenShuffleChanges() {
        val list = songs(60)
        start(list, 10)
        val added = songs(2, first = 900)
        added.forEach { PlaybackQueue.enqueue(state, it) }

        LocalShuffle.set("shuffle")
        assertEquals(added.map { it.id }, upcoming().take(2))
        assertEquals(62, ids().size)
        assertEquals(62, ids().toSet().size)

        LocalShuffle.set("off")
        assertEquals(added.map { it.id } + list.drop(11).map { it.id }, upcoming())
        assertEquals(62, ids().size)
        next()
        assertEquals(added[0].id, state.songId.value)
        assertEquals(62, ids().size)
    }

    @Test
    fun shuffleWhileAHandAddedSongPlaysKeepsEverySongOnce() {
        val list = songs(60)
        start(list, 10)
        val added = songs(2, first = 900)
        added.forEach { PlaybackQueue.enqueue(state, it) }
        next()

        LocalShuffle.set("shuffle")
        assertEquals(added[0].id, state.songId.value)
        assertEquals(added[1].id, upcoming().first())
        assertEquals(62, ids().size)
        assertEquals(62, ids().toSet().size)

        LocalShuffle.set("off")
        assertEquals(listOf(added[1].id) + list.drop(11).map { it.id }, upcoming())
    }

    @Test
    fun aRadioThatArrivesAfterASongWasAddedByHandFollowsThatSong() {
        for (mode in listOf("off", "shuffle")) {
            LocalShuffle.set(mode)
            val station = songs(50)
            start(station.take(1), 0)
            val added = songs(1, first = 900).first()
            PlaybackQueue.enqueue(state, added)
            PlaybackQueue.extend(state, station.drop(1))

            val expected = listOf(station[0].id, added.id) + station.drop(1).map { it.id }
            assertEquals(mode, expected, ids())
            next()
            next()
            assertEquals(mode, station[1].id, state.songId.value)
            assertEquals(mode, station.map { it.id }, ids())
        }
    }

    @Test
    fun playNextWithShuffleOnPlaysNextAndKeepsTheOrder() {
        LocalShuffle.set("shuffle")
        start(songs(60), 0)
        repeat(3) { next() }
        val following = upcoming()
        val added = songs(1, first = 900).first()

        PlaybackQueue.playNext(state, listOf(added), true)
        assertEquals(listOf(added.id) + following, upcoming())
        // A song that was to come later moves up.
        val later = state.queue.value.first { it.id == following[20] }
        PlaybackQueue.playNext(state, listOf(later), true)
        assertEquals(listOf(later.id, added.id) + (following - later.id), upcoming())

        next()
        assertEquals(later.id, state.songId.value)
        next()
        next()
        assertEquals(following.first(), state.songId.value)
        assertEquals(following.drop(1) - later.id, upcoming())
    }

    @Test
    fun playNextForManySongsKeepsThePlayedOnesInPlace() {
        val list = songs(5)
        start(list, 1)

        PlaybackQueue.playNext(state, listOf(list[0], list[4]), true)

        assertEquals(listOf(0, 1, 0, 4, 2, 3).map { 7000 + it }, ids())
        assertEquals(1, state.songIndex.value)
    }

    @Test
    fun aNewListIsShuffledOnceWhileSongsAddedByHandWait() {
        LocalShuffle.set("shuffle")
        start(songs(20), 0)
        val added = songs(2, first = 900)
        PlaybackQueue.enqueueAll(state, added)

        val list = songs(60, first = 100)
        start(list, 7)
        assertEquals(list[7].id, state.songId.value)
        assertEquals(added.map { it.id }, upcoming().take(2))
        val following = upcoming().drop(2)
        assertNotEquals(list.map { it.id } - list[7].id, following)
        assertEquals(59, following.toSet().size)

        repeat(3) { next() }
        assertEquals(following.first(), state.songId.value)
        assertEquals(following.drop(1), upcoming())
        LocalShuffle.set("off")
        assertEquals(list.map { it.id }, ids())
    }

    @Test
    fun aRemovedSongStaysOutWhenShuffleIsSwitchedOff() {
        LocalShuffle.set("shuffle")
        val list = songs(30)
        start(list, 0)
        val at = state.songIndex.value + 4
        val removed = state.queue.value[at]
        assertTrue(QueueActions.removeUpcoming(removed, at))
        val following = upcoming()
        next()
        assertEquals("removing a row does not shuffle again", following.drop(1), upcoming())

        LocalShuffle.set("off")

        assertEquals(list.map { it.id } - removed.id, ids())
    }

    @Test
    fun movingARowOfTheListKeepsTheSongsAddedByHandFirst() {
        val list = songs(10)
        start(list, 0)
        val added = songs(2, first = 900)
        PlaybackQueue.enqueueAll(state, added)

        assertTrue(QueueActions.moveUpcoming(6, 3))

        assertEquals(added.map { it.id } + listOf(4, 1, 2, 3, 5, 6, 7, 8, 9).map { 7000 + it }, upcoming())
        assertEquals(added.map { it.id }, PlaybackQueue.snapshot(state).pending.map { it.song.id })
        assertFalse("a row does not move among the songs added by hand", QueueActions.moveUpcoming(6, 1))
    }

    @Test
    fun pausingOnThePageOfTheListKeepsAnEditedQueue() {
        val list = songs(10)
        start(list, 0)
        val added = songs(1, first = 900)
        PlaybackQueue.enqueueAll(state, added)
        next()
        assertTrue(QueueActions.moveUpcoming(6, 3))
        val edited = ids()

        state.continueList(songs(10))
        assertEquals(edited, ids())
        assertEquals(added[0].id, ids()[state.songIndex.value])

        // The page shows another order now, so the queue takes it.
        state.continueList(list.reversed())
        assertEquals(list.reversed().map { it.id }, ids())
    }

    @Test
    fun aListThatHoldsTheListBeforeIsShuffledAsAWhole() {
        LocalShuffle.set("shuffle")
        val list = songs(200)
        start(list.take(5), 0)
        start(list, 100)

        val following = upcoming().filter { it >= 7005 }
        assertNotEquals(following.sorted(), following)
        assertEquals(list.map { it.id }.toSet(), ids().toSet())
    }

    @Test
    fun previousAmongSongsAddedByHandGoesOnWithThemAfterwards() {
        start(songs(10), 0)
        val added = songs(3, first = 900)
        PlaybackQueue.enqueueAll(state, added)
        repeat(2) { next() }
        assertEquals(added[1].id, state.songId.value)

        val first = state.songIndex.value - 1
        state.updateSongState("", added[0].title, added[0].singer, true, added[0].id, first, "")

        assertEquals(added[0].id, ids()[state.songIndex.value])
        assertEquals(listOf(added[1].id, added[2].id, 7001), upcoming().take(3))
    }

    @Test
    fun aRestartKeepsTheOrderBeforeShufflingAndTheSongsAddedByHand() {
        val list = songs(40)
        LocalShuffle.set("shuffle")
        start(list, 5)
        state.continueWithRadio("Queue test 5")
        val added = songs(2, first = 900)
        PlaybackQueue.enqueueAll(state, added)
        next()
        val before = ids()
        drain()

        resetSessionMemoryForTest()
        LocalShuffle.adopt(null)
        val reopened = CurrentSongState()
        SongPlayer.unbindState(state)
        SongPlayer.bindState(reopened)
        state = reopened
        SessionStartup.restore(context, state)

        assertEquals(before, ids())
        assertEquals("Queue test 5", state.radio)
        assertEquals(listOf(added[1].id), PlaybackQueue.snapshot(state).pending.map { it.song.id })
        LocalShuffle.set("off")
        assertEquals(added[0].id, state.songId.value)
        // The song added by hand plays between the song it followed and the next one of the list.
        assertEquals(listOf(added[1].id) + list.drop(6).map { it.id }, upcoming())
    }

    @Test
    fun autoplayKeepsTheNameOfTheListForItsOwnSongs() {
        val playlist = SpotifyPlaybackContext("playlist", "37i9dQZF1DXcBWIGoYBM5M")
        val list = songs(3)
        state.replaceQueueByUser(list, playlist)
        state.updateSongState("", list[1].title, list[1].singer, true, list[1].id, 1, "")
        val similar = songs(5, first = 60)
        state.noteRecommended(similar)
        PlaybackQueue.extend(state, similar)

        assertEquals("the list's own songs still play from it", playlist, state.playingFrom)
        next()
        next()
        assertEquals(similar[0].id, state.songId.value)
        assertNull(state.playingFrom)
        assertEquals("Recommended tracks", PlayerContextLink.title("Album"))

        drain()
        resetSessionMemoryForTest()
        val reopened = CurrentSongState()
        SongPlayer.unbindState(state)
        SongPlayer.bindState(reopened)
        state = reopened
        SessionStartup.restore(context, state)
        assertEquals("Recommended tracks", PlayerContextLink.title("Album"))
        state.updateSongState("", list[2].title, list[2].singer, true, list[2].id, 2, "")
        assertEquals("the list is known again when its songs are played", playlist, state.playingFrom)

        state.replaceQueueByUser(similar)
        assertFalse(state.isRecommended(similar[0].id))
    }

    @Test
    fun aListOfThePhoneNamesEverySongAlsoAfterARestart() {
        start(songs(3), 0)
        state.nameStartedList(PhoneList("Local Files", Routes.Library.route))
        assertEquals("Local Files", PlayerContextLink.title("Album"))
        next()
        assertEquals("the next song plays from the same list", "Local Files", PlayerContextLink.title("Album"))

        drain()
        resetSessionMemoryForTest()
        val reopened = CurrentSongState()
        SongPlayer.unbindState(state)
        SongPlayer.bindState(reopened)
        state = reopened
        SessionStartup.restore(context, state)
        assertEquals("Local Files", PlayerContextLink.title("Album"))

        start(songs(2, first = 80), 0)
        assertEquals("another list has its own name", "Album", PlayerContextLink.title("Album"))
    }

    @Test
    fun songsTheQueueHoldsAreNotAppendedAgainFromAnotherRelease() {
        val queue = songs(3)
        val again = queue[1].copy(id = 8001, album = "Best of", title = " queue TEST 1 ")
        val other = songs(1, first = 50).first()

        assertEquals(listOf(other), ListEnd.unheard(listOf(queue[0], again, other, other.copy(id = 8002)), queue))
    }

    /** Waits until the session writer has stored everything queued so far. */
    private fun drain() {
        val writer = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
            .get(state) as java.util.concurrent.ExecutorService
        writer.submit {}.get(30, java.util.concurrent.TimeUnit.SECONDS)
    }
}
