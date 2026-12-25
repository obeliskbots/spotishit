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

package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.data.api.Api
import com.music.spotui.queue.QueueTools
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.io.File
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks queue and session changes through the entry points the app uses: concurrent queue
 * producers, whole-list Play next after a start-up restore, duplicate songs in the queue,
 * metadata patches of hand-added duplicates, a session write that throws, and the shuffle
 * publication.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackSessionPathsTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val queueDir get() = File(context.filesDir, "playback-session")

    @Before
    fun setUp() {
        context.getSharedPreferences("PlaybackState", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("PlaybackPosition", Context.MODE_PRIVATE).edit().clear().commit()
        queueDir.deleteRecursively()
        resetSessionMemoryForTest()
        installApplication()
        // The shuffle mode is process-wide, and a test before this one can have switched it on.
        LocalShuffle.set("off")
    }

    /**
     * H1: a worker changing the queue while the main thread selects songs never leaves an older
     * save. Each thread saves after its own last change, so the stored session must describe the
     * state as it is after both threads have stopped; no further selection is made before the
     * check.
     */
    @Test
    fun concurrentQueueProducersLeaveTheLatestSelectionStored() {
        val queue = songs(20)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 0)
        val stop = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val worker = thread(name = "queue-producer") {
            try {
                var n = 0
                while (!stop.get()) {
                    // Recommendations appended from a worker, as the radio paths did before the fix.
                    state.updateQueue(state.queue.value.take(20) + songs(1, first = 100 + (n++ % 7)))
                }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        try {
            for (i in 0 until 400) select(state, state.queue.value, i % 20)
        } finally {
            stop.set(true)
            worker.join(10_000L)
        }
        assertFalse("the worker did not stop", worker.isAlive)
        failure.get()?.let { throw it }
        drain(state)

        assertStoredSessionIsTheCurrentState(state)
    }

    /**
     * H1, forced interleaving: the worker reads the state for its save and is held there until
     * the main thread has selected another song and is waiting to save it. The worker's save,
     * made from the older state, must not be the one that is stored.
     */
    @Test
    fun staleReadIsNeverStoredAfterANewerSelection() {
        val queue = songs(20)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 0)
        drain(state)

        val main = Thread.currentThread()
        val readDone = CountDownLatch(1)
        val held = AtomicBoolean(false)
        val waitedForMain = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        lateinit var worker: Thread
        state.beforePublishForTest = {
            if (Thread.currentThread() === worker && held.compareAndSet(false, true)) {
                readDone.countDown()
                // Wait until the main thread has made its newer selection and waits to publish
                // its save. Without the publication lock it never waits, and this gives up.
                val deadline = System.currentTimeMillis() + 2_000L
                while (main.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(1)
                waitedForMain.set(main.state == Thread.State.BLOCKED)
            }
        }
        worker = thread(name = "queue-producer", start = false) {
            try {
                state.updateQueue(queue + songs(1, first = 100))
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        try {
            worker.start()
            assertTrue("the worker did not reach its save", readDone.await(5, TimeUnit.SECONDS))
            select(state, state.queue.value, 7)
        } finally {
            worker.join(10_000L)
            state.beforePublishForTest = null
        }
        assertFalse("the worker did not stop", worker.isAlive)
        failure.get()?.let { throw it }
        drain(state)

        assertTrue("the main thread never waited for the worker's save", waitedForMain.get())
        assertEquals(7, state.songIndex.value)
        assertStoredSessionIsTheCurrentState(state)
    }

    /** The list the music plays from is known while it is shuffled, edited and after a restart. */
    @Test
    fun theStartedListStaysKnownWhileShuffledAndEdited() {
        val list = SpotifyPlaybackContext.playlist("37i9dQZF1DXcBWIGoYBM5M")
        val state = CurrentSongState()
        val vm = PlayerViewModel(state, AppRepository(Api(context)))
        state.replaceQueueByUser(songs(5), list)
        select(state, state.queue.value, 0)
        vm.playNext(songs(1, first = 100)[0])
        assertEquals(null, state.spotifyPlaybackContext.value)
        assertEquals(list, state.playingFrom)

        state.startShuffled(songs(5), list)
        select(state, state.queue.value, 0)
        assertEquals(list, state.playingFrom)
        drain(state)
        resetSessionMemoryForTest()
        val reopened = CurrentSongState()
        SessionStartup.restore(context, reopened)
        assertEquals(list, reopened.playingFrom)
        if (reopened.shuffle.value) assertEquals(null, reopened.spotifyPlaybackContext.value)

        state.replaceQueueByUser(songs(3, first = 50))
        assertEquals(null, state.playingFrom)
    }

    /** The stored session names the current song, its index and the whole current queue. */
    private fun assertStoredSessionIsTheCurrentState(state: CurrentSongState) {
        val currentQueue = state.queue.value
        val currentId = state.songId.value
        val storedIndex = state.songIndex.value
        val index = if (storedIndex in currentQueue.indices && currentQueue[storedIndex].id == currentId) {
            storedIndex
        } else {
            currentQueue.indexOfFirst { it.id == currentId }
        }
        resetSessionMemoryForTest()
        val saved = loadLastPlaybackSession(context)!!
        assertEquals(currentId, saved.song.id)
        assertEquals(index, saved.songIndex)
        assertEquals(currentQueue.map { it.id }, saved.queue.map { it.id })
    }

    /**
     * M20: single-song Play next anchors on the selected copy of a song that the queue holds
     * twice, and the selection follows that copy when an earlier row is removed.
     */
    @Test
    fun playNextAnchorsOnTheSelectedCopyOfARepeatedSong() {
        val (a, b, c) = songs(3)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b, a, c))
        select(state, state.queue.value, 2)
        val vm = PlayerViewModel(state, AppRepository(Api(context)))

        vm.playNext(b)

        assertEquals(listOf(a, a, b, c).map { it.id }, state.queue.value.map { it.id })
        assertEquals(1, state.songIndex.value)
        assertEquals(a.id, state.songId.value)
    }

    /**
     * H2: Play next of the playing song alone after a start-up restore changes nothing, and a
     * real insertion edits the whole restored queue, which the next start restores.
     */
    @Test
    fun playNextOfThePlayingSongKeepsTheStoredQueue() {
        val queue = songs(50)
        assertTrue(saveLastPlayback(context, queue[10], queue, 10, "playlist", "abc"))
        resetSessionMemoryForTest()
        val state = CurrentSongState()
        SessionStartup.restore(context, state)
        assertEquals(queue, state.queue.value)
        val vm = PlayerViewModel(state, AppRepository(Api(context)))

        assertEquals(0, QueueTools.playNext(context, vm, listOf(queue[10])))
        assertEquals(queue, state.queue.value)
        val extra = songs(1, first = 500)[0]
        assertEquals(1, QueueTools.playNext(context, vm, listOf(extra, queue[10])))
        assertEquals(51, state.queue.value.size)
        assertEquals(extra.id, state.queue.value[11].id)
        state.persistSessionState()
        drain(state)

        resetSessionMemoryForTest()
        val restored = loadLastPlaybackSession(context)!!
        assertEquals(51, restored.queue.size)
        assertEquals(10, restored.songIndex)
        assertEquals(extra.id, restored.queue[11].id)
    }

    /** M5: with the same song twice, Next and Play next follow the selected copy. */
    @Test
    fun duplicateSongsFollowTheSelectedCopy() {
        val (a, b, c) = songs(3)
        val d = songs(1, first = 9)[0]
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b, a, c))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 2, a.album)
        val vm = PlayerViewModel(state, AppRepository(Api(context)))

        assertEquals(2, vm.currentPositionIn(state.queue.value))

        assertEquals(1, QueueTools.playNext(context, vm, listOf(d)))
        assertEquals(listOf(a, b, a, d, c), state.queue.value)
    }

    /**
     * M6: filling the length of a hand-added copy changes only that copy; the playlist copy of
     * the same song keeps its date and length when the hand-added queue is cleared.
     */
    @Test
    fun durationFillOfAHandAddedDuplicateKeepsThePlaylistCopy() {
        val (x, y) = songs(2).map { it.copy(addedAt = 1_000L + it.id) }
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(x, y))
        state.updateSongState(y.coverUri, y.title, y.singer, false, y.id, 1, y.album)
        val manual = x.copy(addedAt = null, durationMs = 0)
        assertTrue(PlaybackQueue.enqueue(state, manual))
        assertEquals(listOf(x, y, manual), state.queue.value)

        state.updateMissingDuration(x.url, 180_000)
        assertEquals(200_000, state.queue.value[0].durationMs)
        assertEquals(180_000, state.queue.value[2].durationMs)

        PlaybackQueue.clearManual(state)
        val cleared = state.queue.value
        assertEquals(listOf(x.id, y.id), cleared.map { it.id })
        assertEquals(x.addedAt, cleared[0].addedAt)
        assertEquals(200_000, cleared[0].durationMs)
    }

    /** M11: a session write that throws does not stop the same state from being saved later. */
    @Test
    fun throwingWriteDoesNotSuppressTheSameSave() {
        val queue = songs(5)
        val state = CurrentSongState()
        val instance = MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val app = instance.get(null)
        // A writer whose first write throws: the application instance is missing while it runs.
        var failNext = true
        val writer = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                if (failNext) {
                    failNext = false
                    instance.set(null, null)
                    try { command.run() } finally { instance.set(null, app) }
                } else {
                    command.run()
                }
            }
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
        val original = field.get(state)
        field.set(state, writer)
        try {
            state.replaceQueueByUser(queue)
            select(state, queue, 3)
            assertFalse(failNext)
            resetSessionMemoryForTest()
            assertEquals(null, loadLastPlaybackSession(context))

            // The same state is requested again and now stored.
            state.persistSessionState()
            resetSessionMemoryForTest()
            val saved = loadLastPlaybackSession(context)!!
            assertEquals(queue[3].id, saved.song.id)
            assertEquals(3, saved.songIndex)
        } finally {
            field.set(state, original)
        }
    }

    /**
     * M47: the selected song's session write throws, so a position sampled for it meets the
     * record of the song before and is refused. The position is kept and stored as soon as the
     * song's session is committed (here by a repeat change), so a later sample of the same
     * position, which the throttle skips, loses nothing. A kept position is dropped as soon as
     * another song is selected, so it never reaches a later selection of the same song.
     */
    @Test
    fun positionRefusedBeforeAFailedSessionWriteIsStoredWithTheNextCommit() {
        val queue = songs(6)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 0)
        drain(state)
        val instance = MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val app = instance.get(null)
        var failNext = false
        val writer = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                if (failNext) {
                    failNext = false
                    instance.set(null, null)
                    try { command.run() } finally { instance.set(null, app) }
                } else {
                    command.run()
                }
            }
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
        val original = field.get(state)
        field.set(state, writer)
        try {
            // B's session write throws; its position is refused against A's record.
            failNext = true
            select(state, queue, 3)
            assertFalse(failNext)
            state.persistPosition(queue[3].url, 40_000L)
            resetSessionMemoryForTest()
            assertEquals(queue[0].id, loadLastPlaybackSession(context)!!.song.id)

            // A repeat change commits B; the kept position is stored with it.
            state.setTrackRepeat(TrackRepeat.ON)
            resetSessionMemoryForTest()
            val saved = loadLastPlaybackSession(context)!!
            assertEquals(queue[3].id, saved.song.id)
            assertEquals(40_000L, saved.positionMs)

            // A refused position of a song that is no longer selected is not stored later.
            failNext = true
            select(state, queue, 4)
            state.persistPosition(queue[4].url, 25_000L)
            select(state, queue, 5)
            resetSessionMemoryForTest()
            val moved = loadLastPlaybackSession(context)!!
            assertEquals(queue[5].id, moved.song.id)
            assertEquals(0L, moved.positionMs)

            // The kept position belongs to one selection of the song: after another song was
            // selected (its write failing too) and the song is chosen again, it starts at 0.
            failNext = true
            select(state, queue, 1)
            state.persistPosition(queue[1].url, 33_000L)
            failNext = true
            select(state, queue, 2)
            select(state, queue, 1)
            resetSessionMemoryForTest()
            val again = loadLastPlaybackSession(context)!!
            assertEquals(queue[1].id, again.song.id)
            assertEquals(0L, again.positionMs)
        } finally {
            field.set(state, original)
        }
    }

    /**
     * Astra review M57: B's session write fails and its position of 40 s is refused and kept.
     * After storage recovers, the listener starts the same B at the same row again from the
     * beginning (a browser pick records its choice first). That is a new selection: the commit
     * of the restart does not store the old 40 s, so B reopens at 0. A repeat change, which is not
     * a new selection, still stores a kept position (see the test above).
     */
    @Test
    fun positionRefusedBeforeAFailedWriteIsDroppedWhenTheSameRowIsStartedAgain() {
        val queue = songs(6)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 0)
        drain(state)
        val instance = MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val app = instance.get(null)
        var failNext = false
        val writer = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                if (failNext) {
                    failNext = false
                    instance.set(null, null)
                    try { command.run() } finally { instance.set(null, app) }
                } else {
                    command.run()
                }
            }
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
        val original = field.get(state)
        field.set(state, writer)
        try {
            failNext = true
            select(state, queue, 3)
            state.persistPosition(queue[3].url, 40_000L)
            resetSessionMemoryForTest()
            assertEquals(queue[0].id, loadLastPlaybackSession(context)!!.song.id)

            // The listener starts B again at the same row; storage works again.
            state.noteUserChoice()
            select(state, queue, 3)
            resetSessionMemoryForTest()
            val restarted = loadLastPlaybackSession(context)!!
            assertEquals(queue[3].id, restarted.song.id)
            assertEquals(3, restarted.songIndex)
            assertEquals(0L, restarted.positionMs)
        } finally {
            field.set(state, original)
        }
    }

    /**
     * L4: starting a new shuffled list that holds the playing song, while shuffle is off, stores
     * nothing until the first song is selected; that save holds the new list, its row and the
     * shuffle flag together.
     */
    @Test
    fun startingAShuffledListStoresListRowAndFlagTogether() {
        val queue = songs(6)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 2)
        drain(state)
        val writes = mutableListOf<Pair<Int, Boolean>>()
        val writer = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                command.run()
                resetSessionMemoryForTest()
                loadLastPlaybackSession(context)?.let { writes += it.song.id to it.shuffle }
            }
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
        val original = field.get(state)
        field.set(state, writer)
        try {
            val first = state.startShuffled(listOf(queue[2]) + songs(4, first = 50))!!
            assertTrue(writes.isEmpty())
            val index = state.queue.value.indexOfFirst { it.id == first.id }
            state.updateSongState(first.coverUri, first.title, first.singer, false, first.id, index, first.album)
            assertEquals(listOf(first.id to true), writes)
        } finally {
            field.set(state, original)
            // The local shuffle mode is process-wide; later tests expect it off.
            com.music.spotui.play.LocalShuffle.noted(state, false, emptyList())
        }
    }

    /** L1: a shuffle publishes the list, the index and the flag with one save. */
    @Test
    fun shufflePublicationIsOneSave() {
        val queue = songs(6)
        val state = CurrentSongState()
        state.replaceQueueByUser(queue)
        select(state, queue, 0)
        drain(state)
        // A writer that runs every request at once, so an intermediate state would be stored.
        val writes = mutableListOf<Boolean?>()
        val writer = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                command.run()
                resetSessionMemoryForTest()
                writes += loadLastPlaybackSession(context)?.shuffle
            }
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
        val original = field.get(state)
        field.set(state, writer)
        try {
            val shuffled = listOf(queue[0]) + queue.drop(1).reversed()
            state.applyQueueState(shuffled, null, 0, true)
            assertEquals(listOf<Boolean?>(true), writes)
            resetSessionMemoryForTest()
            val saved = loadLastPlaybackSession(context)!!
            assertEquals(shuffled.map { it.id }, saved.queue.map { it.id })
            assertTrue(saved.shuffle)
        } finally {
            field.set(state, original)
        }
    }

    private fun select(state: CurrentSongState, queue: List<SongsModel>, index: Int) {
        val song = queue[index]
        state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, index, song.album)
    }

    /** Waits until the session writer has run everything queued so far. */
    private fun drain(state: CurrentSongState) {
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter")
        field.isAccessible = true
        (field.get(state) as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
    }

    /** The session writer saves through [MyApplication.instance]; the test context stands behind it. */
    private fun installApplication() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    private fun songs(count: Int, first: Int = 0): List<SongsModel> = List(count) { n ->
        val i = first + n
        SongsModel(
            id = 900 + i,
            title = "Session path test $i",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:sessionpath$i",
            durationMs = 200_000,
        )
    }
}
