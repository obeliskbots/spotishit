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
import android.net.ConnectivityManager
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.repository.AppRepository
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What follows when a list has ended, with Autoplay as it is after an install. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListEndTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        ListEnd.repository = AppRepository(Api(context))
    }

    @After
    fun tearDown() {
        ListEnd.repository = null
        SongPlayer.unbindState(state)
        // All tests of a process share the player, which would go on naming songs of the ended list.
        SongPlayer::class.java.getDeclaredField("listEndCue").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
    }

    @Test
    fun autoplayIsOnUntilTheListenerTurnsItOff() {
        assertTrue(ListEnd.autoplay(context))
        ListEnd.setAutoplay(context, false)
        assertFalse(ListEnd.autoplay(context))
    }

    @Test
    fun withoutAConnectionTheListStopsAtOnce() {
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        playLastOf(songs(3))

        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))

        // The request runs on another thread; the player's own clock moves by one second at most.
        repeat(20) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        assertEquals(0, state.songIndex.value)
        assertFalse(state.playingState.value)
    }

    @Test
    fun aListWithoutCatalogSongsStops() {
        playLastOf(songs(3).map { it.copy(url = "episode:${it.id}", spotifyTrackId = "") })

        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))

        assertEquals(0, state.songIndex.value)
        assertFalse(state.playingState.value)
    }

    private fun playLastOf(list: List<SongsModel>) {
        state.replaceQueueByUser(list)
        val song = list.last()
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, list.lastIndex, "")
    }

    private fun songs(count: Int) = List(count) { i ->
        SongsModel(
            id = 9000 + i,
            title = "List end $i",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:listend$i",
            spotifyTrackId = "listend$i",
            durationMs = 200_000,
        )
    }
}
