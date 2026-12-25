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
import com.music.spotui.connect.ConnectPlayerBridge
import com.music.spotui.data.entity.SongsModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Astra review M61: a start paused before its route started stays paused. The prepared standby,
 * which starts playing as it is adopted, does not serve it; the web player, which cannot load
 * paused, does not start it until Play, and Play then starts it from the position it holds. A
 * paused pick from another device pauses the current song also while it is still loading.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PausedStartTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val trackId = "0ddddddddddddddddddddd"
    private val song = SongsModel(
        id = 41,
        title = "Paused start",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:$trackId",
        spotifyTrackId = trackId,
        durationMs = 200_000,
    )
    private val token = 8_000_000_000L

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.registerSongs(listOf(song))
        SongPlayer.currentRequest = song.url
        field("currentRequestToken").setLong(null, token)
        // The player is one object for all tests of the process; an earlier test may have left it starting.
        for (state in listOf("awaitingStart", "networkRecoveryActive", "holdingFailedTrack")) field(state).setBoolean(null, false)
    }

    @After
    fun tearDown() {
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        field("awaitingStart").setBoolean(null, false)
        field("userPausedRequestToken").setLong(null, -1L)
        field("deferredStartToken").setLong(null, -1L)
        field("keepStartTargetFor").set(null, null)
        restorePoint().clearStart()
        restorePoint().query = null
        restorePoint().positionMs = 0L
        SongPlayer.currentRequest = ""
        val registry = field("songByQuery").get(null)
        registry.javaClass.getMethod("remove", String::class.java).invoke(registry, song.url)
        shadowOf(Looper.getMainLooper()).idle()
        SongPlayer.appCtx = null
    }

    @Test
    fun pausedStartIsNotServedByTheStandby() {
        assertTrue(mayAdoptStandby())

        SongPlayer.pause()

        assertFalse(mayAdoptStandby())
    }

    @Test
    fun pausedStartWaitsForPlayBeforeTheWebPlayerStartsIt() {
        SongPlayer.pause()

        assertTrue("held back instead of starting the web player", deferPausedStart())
        assertTrue(SongPlayer.startPending())
        // A seek while it waits is the position it starts from.
        assertTrue(SongPlayer.seekTo(42_000L))
        assertEquals(42_000L, restorePoint().startTarget(song.url))

        SongPlayer.play()

        assertNotEquals("Play starts the request again", token, field("currentRequestToken").getLong(null))
        assertEquals(song.url, SongPlayer.currentRequest)
        assertEquals(-1L, field("deferredStartToken").getLong(null))
        assertEquals("the held position goes with that start", 42_000L, restorePoint().startTarget(song.url))
    }

    @Test
    fun startThatWasNotPausedIsNotHeldBack() {
        assertFalse(deferPausedStart())
        assertFalse(SongPlayer.startPending())
    }

    @Test
    fun pausedPickOfTheLoadingSongPausesIt() {
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(song))
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.bindState(state)
        // The song is still starting: the player intends to play but does not report playing.
        field("awaitingStart").setBoolean(null, true)

        ConnectPlayerBridge(context).playWithContext(null, song.url, 0, 0L, true)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(token, field("userPausedRequestToken").getLong(null))
        assertFalse(field("awaitingStart").getBoolean(null))
    }

    private fun mayAdoptStandby(): Boolean =
        SongPlayer::class.java.getDeclaredMethod("mayAdoptStandby", String::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(SongPlayer, song.url, token) as Boolean

    private fun deferPausedStart(): Boolean =
        SongPlayer::class.java.getDeclaredMethod("deferPausedStart", String::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(SongPlayer, song.url, token) as Boolean

    private fun restorePoint() = field("restorePoint").get(null) as RestorePoint

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}
