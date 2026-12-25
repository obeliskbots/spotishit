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

package com.music.spotui.podcast

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks that podcast episodes are added to the queue, moved, removed and stored among songs as songs are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeQueueTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    private val songs = List(4) { i ->
        SongsModel(8100 + i, "Song $i", "Album", "Artist", "", "spotify:track:episodequeue$i", durationMs = 200_000)
    }
    private val first = episode("0000000000000000000001", "First")
    private val second = episode("0000000000000000000002", "Second")

    private fun episode(id: String, title: String) = SongsModel(
        "episode:$id".hashCode() and 0x7fffffff, title, "The Show", "The Show", "https://example.invalid/$id.jpg",
        "episode:$id", durationMs = 3_600_000,
    )

    @Before
    fun setUp() {
        // The session writer saves through MyApplication.instance; the test context stands behind it.
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
        state.replaceQueueByUser(songs)
        state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, "")
    }

    @After
    fun tearDown() {
        // The queue's announcements are posted; those left over would count in the next test class.
        shadowOf(Looper.getMainLooper()).idle()
        awaitSession()
        SongPlayer.unbindState(state)
    }

    /** Waits for the session writer, which stores the queue on its own thread. */
    private fun awaitSession() {
        val writer = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }
            .get(state) as java.util.concurrent.ExecutorService
        writer.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun titles() = state.queue.value.map { it.title }

    @Test
    fun episodesJoinTheQueueBetweenSongs() {
        assertTrue(PlaybackQueue.enqueue(state, first))
        assertTrue(PlaybackQueue.enqueue(state, songs[3]))
        assertTrue(PlaybackQueue.enqueue(state, second))
        assertEquals(listOf("Song 0", "First", "Song 3", "Second", "Song 1", "Song 2", "Song 3"), titles())
    }

    @Test
    fun aQueuedEpisodeIsMovedAndRemoved() {
        PlaybackQueue.enqueue(state, first)
        PlaybackQueue.enqueue(state, second)
        PlaybackQueue.moveManual(PlaybackQueue.snapshot(state).pending[1].ticket, 0)
        assertEquals(listOf("Song 0", "Second", "First", "Song 1"), titles().take(4))
        PlaybackQueue.removeManual(PlaybackQueue.snapshot(state).pending[1].ticket)
        assertEquals(listOf("Song 0", "Second", "Song 1"), titles().take(3))
    }

    @Test
    fun queuedEpisodesAreThereAfterARestart() {
        PlaybackQueue.enqueue(state, first)
        PlaybackQueue.enqueue(state, songs[2])
        PlaybackQueue.enqueue(state, second)
        val before = state.queue.value
        awaitSession()

        resetSessionMemoryForTest()
        SongPlayer.unbindState(state)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        SessionStartup.restore(context, state)
        assertEquals(before, state.queue.value)
        assertEquals(listOf("First", "Song 2", "Second"), PlaybackQueue.snapshot(state).pending.map { it.song.title })
    }
}
