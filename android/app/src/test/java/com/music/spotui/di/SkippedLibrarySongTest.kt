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

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.Process
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.update.AppNotice
import com.music.spotui.update.ConnectivitySnapshot
import com.music.spotui.update.NetworkNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** A song of an extension that cannot play is passed over, and the listener who chose it learns why. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SkippedLibrarySongTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val token = 8_400_000_000L
    // Without an activity on screen the messages stay in the waiting list, where they can be read.
    private val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
    private val notices get() = field("notices").get(SongPlayer) as FailureNotices
    private val songs = listOf(song(61, "server:com.example.library/1"), song(62, "content://media/external/audio/media/62"))

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        val process = ActivityManager.RunningAppProcessInfo("app", Process.myPid(), null)
        process.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
        connection(ConnectivitySnapshot(true, true, true, false, 50_000, false))
        waiting.clear()
        forgetFailures()
        SongPlayer.appCtx = context
        SongPlayer.registerSongs(songs)
        val state = CurrentSongState()
        state.replaceQueueByUser(songs)
        state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, songs[0].album)
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = songs[0].url
        field("currentRequestToken").setLong(null, token)
        field("lastFailureWasNetwork").setBoolean(null, false)
        notices.serverFailure = songs[0].url to "Turn it on in Extensions"
    }

    @After
    fun tearDown() {
        waiting.clear()
        field("boundState").set(null, null)
        field("userStartedRequest").set(null, null)
        notices.serverFailure = null
        SongPlayer.currentRequest = ""
        shadowOf(Looper.getMainLooper()).idle()
        forgetFailures()
        SongPlayer.appCtx = null
        connection(null)
    }

    @Test
    fun aChosenSongNamesTheReason() {
        field("userStartedRequest").set(null, songs[0].url)
        assertEquals(listOf("Turn it on in Extensions"), noticesAfterFailure())
    }

    @Test
    fun aSongTheQueueReachedIsPassedOverQuietly() = assertEquals(emptyList<String>(), noticesAfterFailure())

    private fun noticesAfterFailure(): List<String> {
        SongPlayer::class.java.getDeclaredMethod(
            "failTerminallyOnMain",
            Context::class.java, String::class.java, Long::class.java, Boolean::class.java, Boolean::class.java,
        ).apply { isAccessible = true }.invoke(SongPlayer, context, songs[0].url, token, true, false)
        assertEquals("the queue moves on", songs[1].url, SongPlayer.currentRequest)
        shadowOf(Looper.getMainLooper()).idle()
        return waiting.map { it.text }
    }

    /** All tests of a process share one player; this takes back the failures an earlier one left in it. */
    private fun forgetFailures() {
        for (name in listOf("holdingFailedTrack", "awaitingStart", "networkRecoveryActive")) field(name).setBoolean(null, false)
        field("consecutiveFailureSkips").setInt(null, 0)
        (field("failedQueueIds").get(SongPlayer) as MutableCollection<*>).clear()
        songs.forEach { PlaybackTransitionGuard.clearFailed(it.id) }
    }

    private fun song(id: Int, url: String) = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = url,
        spotifyTrackId = "",
        durationMs = 40_000,
    )

    private fun connection(now: ConnectivitySnapshot?) =
        NetworkNotice::class.java.getDeclaredField("lastSnapshot").apply { isAccessible = true }.set(null, now)

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}
