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
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.play.LocalShuffle
import com.music.spotui.queue.QueueTools
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Checks the start-up restore (see [SessionStartup]): it reads the whole stored session, its
 * queue file included, before it returns, so every later change (Next, an insertion, a new list)
 * works on the whole queue and the next start restores the whole queue. An unreadable queue file
 * restores nothing and keeps the stored session, and a record written by the previous release
 * (queue inline) is restored whole and moved to the file layout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionStartupRestoreTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("PlaybackState", Context.MODE_PRIVATE)
    private val queueDir get() = File(context.filesDir, "playback-session")
    private val PLAYLIST = "37i9dQZF1DXcBWIGoYBM5M"

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        context.getSharedPreferences("PlaybackPosition", Context.MODE_PRIVATE).edit().clear().commit()
        queueDir.deleteRecursively()
        resetSessionMemoryForTest()
        installApplication()
        SongPlayer.appCtx = context
        resetPlayer()
    }

    /** The playback states of the running test. One that still saves would write its session into the next test. */
    private val states = mutableListOf<CurrentSongState>()

    private fun newState() = CurrentSongState().also { states += it }

    @After
    fun tearDown() {
        states.forEach(::drain)
        resetPlayer()
        SongPlayer.appCtx = null
    }

    /** Clears what a start, a seek or shuffle leaves in the player's objects between tests, also those of other classes. */
    private fun resetPlayer() {
        LocalShuffle.adoptRemote("off")
        SongPlayer.currentRequest = ""
        val point = restorePoint()
        point.clearStart()
        point.query = null
        point.positionMs = 0L
        val throttle = ResumePoint::class.java.getDeclaredField("throttle").apply { isAccessible = true }.get(ResumePoint)
        ResumeThrottle::class.java.getDeclaredField("query").apply { isAccessible = true }.set(throttle, null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The whole queue, the stored row and the stored position are in place when restore returns. */
    @Test
    fun restoreReadsTheWholeQueueAtTheStoredSongAndPosition() {
        val queue = songs(1_000)
        assertTrue(saveLastPlayback(context, queue[500], queue, 500, "playlist", PLAYLIST))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[500].url, 90_000L))

        val state = restore()

        assertEquals(queue, state.queue.value)
        assertEquals(500, state.songIndex.value)
        assertEquals(queue[500].id, state.songId.value)
        assertEquals(queue[500].title, state.title.value)
        assertEquals(PLAYLIST, state.spotifyPlaybackContext.value?.id)
        val point = restorePoint()
        assertEquals(queue[500].url, point.query)
        assertEquals(90_000L, point.positionMs)
    }

    /** The activity reads ahead on another thread; nothing is selected before it asks for the result. */
    @Test
    fun aSessionReadAheadIsRestoredWhenAsked() {
        val queue = songs(300)
        assertTrue(saveLastPlayback(context, queue[120], queue, 120, "playlist", PLAYLIST))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[120].url, 45_000L))
        resetSessionMemoryForTest()
        val state = newState()

        val restoreSession = SessionStartup.begin(context, state)
        assertEquals("", state.title.value)
        restoreSession()

        assertEquals(queue, state.queue.value)
        assertEquals(120, state.songIndex.value)
        assertEquals(queue[120].title, state.title.value)
        assertEquals(45_000L, restorePoint().positionMs)
    }

    /** A song that was chosen while the session was read stays; so does one from before. */
    @Test
    fun aSessionReadAheadNeverReplacesAChosenSong() {
        val queue = songs(3)
        assertTrue(saveLastPlayback(context, queue[1], queue, 1))
        resetSessionMemoryForTest()
        val state = newState()
        val chosen = songs(1, first = 7_000).single()

        val restoreSession = SessionStartup.begin(context, state)
        select(state, chosen, 0)
        restoreSession()
        SessionStartup.begin(context, state)()

        assertEquals(chosen.id, state.songId.value)
        assertTrue(state.queue.value.none { it in queue })
    }

    /** A queue file that cannot be read restores nothing, and the page's own restore may try again. */
    @Test
    fun aReadAheadThatFailsLeavesTheSessionStored() {
        val queue = songs(20)
        assertTrue(saveLastPlayback(context, queue[4], queue, 4))
        resetSessionMemoryForTest()
        val file = queueDir.listFiles().orEmpty().single { it.isFile && !it.name.endsWith(".order") }
        val content = file.readBytes()
        file.writeText("[")
        val state = newState()

        SessionStartup.begin(context, state)()
        assertEquals("", state.title.value)

        file.writeBytes(content)
        SessionStartup.restore(context, state)
        assertEquals(queue, state.queue.value)
    }

    /**
     * Next after a cold start, then a kill: the next start restores the whole queue at the new row
     * and its new position. Next goes through the view model, from the restored list.
     */
    @Test
    fun reopenAfterNextRestoresTheWholeQueue() {
        val queue = songs(1_000)
        assertTrue(saveLastPlayback(context, queue[999], queue, 999))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[999].url, 120_000L))
        val state = restore()
        val restored = state.queue.value

        // Next from the last row wraps to the first row of the whole queue.
        PlayerViewModel(state, AppRepository(Api(context))).playNextSongs(restored, context)
        assertEquals(0, state.songIndex.value)
        state.persistPosition(restored[0].url, 15_000L)
        drain(state)

        val reopened = restore()
        assertEquals(queue, reopened.queue.value)
        assertEquals(0, reopened.songIndex.value)
        assertEquals(queue[0].id, reopened.songId.value)
        assertEquals(15_000L, restorePoint().positionMs)
    }

    /** H11: an insertion right after the restore edits the whole queue, which the next start restores. */
    @Test
    fun editRightAfterTheRestoreKeepsTheWholeQueue() {
        val queue = songs(1_000)
        assertTrue(saveLastPlayback(context, queue[500], queue, 500))
        val state = restore()
        val restored = state.queue.value

        // Play next, the listener's insertion, edits the restored list.
        val added = songs(2, first = 6_000)
        val vm = PlayerViewModel(state, AppRepository(Api(context)))
        assertEquals(2, QueueTools.playNext(context, vm, added))
        val edited = state.queue.value
        assertEquals(restored.subList(0, 501) + added + restored.subList(501, 1_000), edited)
        drain(state)

        val reopened = restore()
        assertEquals(1_002, reopened.queue.value.size)
        assertEquals(edited, reopened.queue.value)
        assertEquals(500, reopened.songIndex.value)
    }

    /**
     * A kill while a changed queue was being written leaves its partial files behind; the next
     * start restores the whole queue of the last committed record and ignores them.
     */
    @Test
    fun killDuringAQueueWriteRestoresTheCommittedQueue() {
        val queue = songs(300)
        assertTrue(saveLastPlayback(context, queue[120], queue, 120))
        // What a kill can leave behind: a temporary file and a finished queue file that no
        // committed record names.
        File(queueDir, "queue-zzzz-00000000.json.tmp").writeText("[{\"id\":1,\"tit")
        File(queueDir, "queue-zzzz-11111111.json").writeText("[]")

        val state = restore()
        assertEquals(queue, state.queue.value)
        assertEquals(120, state.songIndex.value)

        // The next save removes the files no record names.
        select(state, queue[121], 121)
        drain(state)
        assertEquals(1, queueDir.listFiles()!!.size)
    }

    /**
     * A kill after the new queue file is complete but before the record names it: the committed
     * queue file is still there and the next start restores the committed session.
     */
    @Test
    fun killBeforeTheRecordIsCommittedKeepsTheCommittedQueue() {
        val queue = songs(300)
        assertTrue(saveLastPlayback(context, queue[120], queue, 120))
        val committed = queueDir.listFiles()!!.single { it.name.endsWith(".json") }
        val bytes = committed.readBytes()

        val longer = queue + songs(5, first = 7_000)
        stopSaveAt(com.music.spotui.data.preferences.STAGE_QUEUE_STORED) {
            saveLastPlayback(context, longer[200], longer, 200)
        }
        assertTrue(committed.isFile)
        assertTrue(bytes.contentEquals(committed.readBytes()))

        val reopened = restore()
        assertEquals(queue, reopened.queue.value)
        assertEquals(120, reopened.songIndex.value)
    }

    /**
     * A kill after the record is committed but before older queue files are removed: the next
     * start restores the new session, and the next save removes the older file.
     */
    @Test
    fun killAfterTheCommitRestoresTheNewQueue() {
        val queue = songs(300)
        assertTrue(saveLastPlayback(context, queue[120], queue, 120))

        val longer = queue + songs(5, first = 7_000)
        stopSaveAt(com.music.spotui.data.preferences.STAGE_COMMITTED) {
            saveLastPlayback(context, longer[200], longer, 200)
        }
        assertEquals(2, queueDir.listFiles()!!.count { it.name.endsWith(".json") })

        val reopened = restore()
        assertEquals(longer, reopened.queue.value)
        assertEquals(200, reopened.songIndex.value)
        select(reopened, longer[201], 201)
        drain(reopened)
        assertEquals(1, queueDir.listFiles()!!.count { it.name.endsWith(".json") })
    }

    /**
     * H12: an unreadable queue file restores nothing, so Next or a save cannot replace the stored
     * session; the next start reads it again. A list the listener starts is saved as usual.
     */
    @Test
    fun unreadableQueueFileRestoresNothingAndKeepsTheStoredSession() {
        val queue = songs(1_000)
        assertTrue(saveLastPlayback(context, queue[500], queue, 500))
        val file = queueDir.listFiles()!!.single { it.name.endsWith(".json") }
        val hidden = File(file.path + ".unreadable")
        assertTrue(file.renameTo(hidden))

        val state = restore()
        assertEquals("", state.title.value)
        assertTrue(state.queue.value.isEmpty())
        state.persistSessionState()
        drain(state)
        assertNotNull(prefs.getString("session", null))
        assertTrue(hidden.isFile)

        assertTrue(hidden.renameTo(file))
        val reopened = restore()
        assertEquals(queue, reopened.queue.value)
        assertEquals(500, reopened.songIndex.value)
        // The restore saves the session it put in place; that write ends before the file is
        // hidden again, so it cannot bring the file back.
        drain(reopened)

        // After another failed read, a list the listener starts replaces the stored session.
        val stored = queueDir.listFiles()!!.single { it.name.endsWith(".json") }
        assertTrue(stored.renameTo(hidden))
        val failed = restore()
        assertEquals("", failed.title.value)
        assertTrue(failed.queue.value.isEmpty())
        val chosen = songs(4, first = 5_000)
        failed.startOrdered(chosen)
        select(failed, chosen[0], 0)
        drain(failed)
        resetSessionMemoryForTest()
        assertEquals(chosen, loadLastPlaybackSession(context)!!.queue)
    }

    /**
     * H14: the widget's Play after a failed queue read reads the stored session again. While the
     * file stays unreadable nothing starts, and after the writer has drained the record, the
     * queue file and the position are unchanged. Once the file reads again, the same Play
     * resumes the whole queue at the stored song and position.
     */
    @Test
    fun widgetPlayAfterAFailedReadKeepsTheStoredSession() {
        val queue = songs(1_000)
        assertTrue(saveLastPlayback(context, queue[500], queue, 500))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[500].url, 90_000L))
        val record = prefs.getString("session", null)
        val file = queueDir.listFiles()!!.single { it.name.endsWith(".json") }
        val bytes = file.readBytes()
        val hidden = File(file.path + ".unreadable")
        assertTrue(file.renameTo(hidden))

        val state = restore()
        assertEquals(SessionStartup.EmptyQueuePlay.KEEP, SessionStartup.playWithEmptyQueue(context, state))
        assertTrue(state.queue.value.isEmpty())
        state.persistSessionState()
        drain(state)
        assertEquals(record, prefs.getString("session", null))
        assertTrue(bytes.contentEquals(hidden.readBytes()))

        assertTrue(hidden.renameTo(file))
        resetSessionMemoryForTest()
        assertEquals(SessionStartup.EmptyQueuePlay.RESUME, SessionStartup.playWithEmptyQueue(context, state))
        assertEquals(queue, state.queue.value)
        assertEquals(500, state.songIndex.value)
        assertEquals(90_000L, restorePoint().positionMs)
        drain(state)
        val reopened = restore()
        assertEquals(queue, reopened.queue.value)
        assertEquals(500, reopened.songIndex.value)
        assertEquals(90_000L, restorePoint().positionMs)
    }

    /** H14: only a first launch, with nothing stored, lets the widget's Play start a new list. */
    @Test
    fun widgetPlayWithNothingStoredMayStartANewList() {
        val state = restore()
        assertEquals(SessionStartup.EmptyQueuePlay.NOTHING_STORED, SessionStartup.playWithEmptyQueue(context, state))
    }

    /**
     * M46: a seek before the first Play moves the stored position, so a restart before Play
     * resumes at the seek. A seek to the start is stored as a confirmed start.
     */
    @Test
    fun seekBeforeTheFirstPlayIsKeptAcrossARestart() {
        val queue = songs(50)
        assertTrue(saveLastPlayback(context, queue[20], queue, 20))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[20].url, 90_000L))
        val state = restore()
        SongPlayer.bindState(state)
        try {
            assertTrue(SongPlayer.seekTo(30_000L))
            drain(state)
            restore()
            assertEquals(30_000L, restorePoint().positionMs)

            val again = restore()
            SongPlayer.bindState(again)
            assertTrue(SongPlayer.seekTo(0L))
            drain(again)
            restore()
            assertEquals(1L, restorePoint().positionMs)
        } finally {
            SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        }
    }

    /**
     * Astra review M35: before the first play after a restore, the reported position and length
     * are the selected song's stored position and catalog length, so relative seeks add up from
     * there (90 s, then 100 s, then 110 s) instead of from zero.
     */
    @Test
    fun relativeSeeksBeforeTheFirstPlayStartFromTheStoredPosition() {
        val queue = songs(50)
        assertTrue(saveLastPlayback(context, queue[20], queue, 20))
        assertTrue(com.music.spotui.data.preferences.saveLastPosition(context, queue[20].url, 90_000L))
        val state = restore()
        SongPlayer.bindState(state)
        try {
            assertEquals(90_000L, SongPlayer.getCurrentPosition())
            assertEquals(queue[20].durationMs.toLong(), SongPlayer.getDuration())
            assertTrue(SongPlayer.seekTo(SongPlayer.getCurrentPosition() + 10_000L))
            assertEquals(100_000L, SongPlayer.getCurrentPosition())
            assertTrue(SongPlayer.seekTo(SongPlayer.getCurrentPosition() + 10_000L))
            assertEquals(110_000L, SongPlayer.getCurrentPosition())
            drain(state)
            restore()
            assertEquals(110_000L, restorePoint().positionMs)
        } finally {
            SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        }
    }

    /**
     * Astra data review M27: an empty ordered, shuffled or replacing start after the restore
     * changes nothing and is not counted as a choice.
     */
    @Test
    fun emptyStartAfterTheRestoreChangesNothing() {
        val queue = songs(200)
        assertTrue(saveLastPlayback(context, queue[50], queue, 50))
        val state = restore()
        val choice = state.latestUserChoice()

        assertNull(state.startOrdered(emptyList()))
        assertNull(state.startShuffled(emptyList()))
        state.replaceQueueByUser(emptyList())

        assertTrue(state.isLatestUserChoice(choice))
        assertEquals(queue, state.queue.value)
        assertEquals(50, state.songIndex.value)
    }

    /**
     * M44: a record written by the previous release holds its queue inline. It is restored whole,
     * then moved once to the file layout, after which the next start restores the same session.
     */
    @Test
    fun recordFromThePreviousReleaseIsRestoredWholeAndMovedToAFile() {
        val queue = songs(300)
        val json = Json { encodeDefaults = true }
        val record = JSONObject()
            .put("song", JSONObject(json.encodeToString(SongsModel.serializer(), queue[120])))
            .put("queue", JSONArray(json.encodeToString(ListSerializer(SongsModel.serializer()), queue)))
            .put("songIndex", 120)
            .put("spotifyContextKind", "playlist")
            .put("spotifyContextId", PLAYLIST)
            .put("shuffle", false)
            .put("repeat", false)
            .put("trackRepeat", "OFF")
        prefs.edit().putString("session", record.toString()).commit()

        // Read through the store alone: a restore into the playback state would also save the
        // session in the file layout right away, which would hide whether the move itself runs.
        resetSessionMemoryForTest()
        val read = loadLastPlaybackSession(context)!!
        assertEquals(queue, read.queue)
        assertEquals(120, read.songIndex)

        // The move runs on its own thread.
        val until = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < until &&
            JSONObject(prefs.getString("session", null)!!).optString("queueFile").isEmpty()
        ) {
            Thread.sleep(10)
        }
        val moved = JSONObject(prefs.getString("session", null)!!)
        assertTrue(moved.optString("queueFile").isNotEmpty())
        assertEquals(0, moved.optJSONArray("queue")?.length() ?: 0)
        assertEquals(1, queueDir.listFiles()!!.count { it.name.endsWith(".json") })

        val reopened = restore()
        assertEquals(queue, reopened.queue.value)
        assertEquals(120, reopened.songIndex.value)
        assertEquals(PLAYLIST, reopened.spotifyPlaybackContext.value?.id)
    }

    /** A second restore in the same process does nothing once a song is selected. */
    @Test
    fun restoreDoesNothingWhenASongIsSelected() {
        val queue = songs(20)
        assertTrue(saveLastPlayback(context, queue[5], queue, 5))
        val state = restore()
        select(state, queue[6], 6)

        SessionStartup.restore(context, state)
        assertEquals(6, state.songIndex.value)
        assertEquals(queue[6].id, state.songId.value)
    }

    private fun restorePoint(): RestorePoint =
        SongPlayer::class.java.getDeclaredField("restorePoint").apply { isAccessible = true }.get(null) as RestorePoint

    /** Runs [save] with the session save stopped, as by a process kill, at [stage]. */
    private fun stopSaveAt(stage: String, save: () -> Unit) {
        com.music.spotui.data.preferences.saveStageForTest = { if (it == stage) throw StopSave() }
        try {
            save()
            throw AssertionError("the save did not reach $stage")
        } catch (_: StopSave) {
        } finally {
            com.music.spotui.data.preferences.saveStageForTest = null
        }
    }

    private class StopSave : RuntimeException()

    /** Runs the start-up restore as a newly started process does, with the real storage. */
    private fun restore(): CurrentSongState {
        resetSessionMemoryForTest()
        val state = newState()
        SessionStartup.restore(context, state)
        return state
    }

    private fun select(state: CurrentSongState, song: SongsModel, index: Int) {
        state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, index, song.album)
    }

    /** Waits until the session writer has run everything queued so far. */
    private fun drain(state: CurrentSongState) {
        val field = CurrentSongState::class.java.getDeclaredField("sessionWriter")
        field.isAccessible = true
        (field.get(state) as ExecutorService).submit {}.get(60, TimeUnit.SECONDS)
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
            id = 10_000 + i,
            title = "Restore test $i",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:restore$i",
            durationMs = 200_000,
        )
    }
}
