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
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.update.AppNotice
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

/** One of the listener's own files that is gone does not hold up the songs after it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OwnFileFailureTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val token = 9_000_000_000L
    private val songs = (1..2).map {
        SongsModel(
            id = 50 + it,
            title = "Own file $it",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "content://media/external/audio/media/$it",
            spotifyTrackId = "",
            durationMs = 40_000,
        )
    }

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.registerSongs(songs)
        val state = CurrentSongState()
        state.replaceQueueByUser(songs)
        state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, songs[0].album)
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = songs[0].url
        field("currentRequestToken").setLong(null, token)
        // The player is one object for all tests of a process, which may have ended in the middle of a failure.
        field("networkRecoveryActive").setBoolean(null, false)
        field("consecutiveFailureSkips").setInt(null, 0)
        (field("failedQueueIds").get(null) as MutableCollection<*>).clear()
    }

    @After
    fun tearDown() {
        field("boundState").set(null, null)
        field("holdingFailedTrack").setBoolean(null, false)
        field("awaitingStart").setBoolean(null, false)
        field("lastFailureWasNetwork").setBoolean(null, false)
        SongPlayer.currentRequest = ""
        shadowOf(Looper.getMainLooper()).idle()
        SongPlayer.appCtx = null
    }

    @Test
    fun theQueueMovesOnAlsoWithoutAConnection() {
        // Robolectric's network is not validated, and an earlier song may have failed on it.
        field("lastFailureWasNetwork").setBoolean(null, true)

        fail(songs[0].url, networkFailure = true)

        assertEquals(songs[1].url, SongPlayer.currentRequest)
    }

    /** A tapped file that is gone was passed over without a word. */
    @Test
    fun aTappedFileThatIsGoneIsNamedSo() = assertEquals(listOf("No longer available"), told(granted = true, missing = true))

    @Test
    fun aTappedFileThatCannotBePlayedSaysSo() = assertEquals(listOf("Couldn't play this track"), told(granted = true, missing = false))

    @Test
    fun withoutThePermissionTheMessageAsksForIt() = assertEquals(listOf("Allow access to music files"), told(granted = false, missing = true))

    /** What the listener is told after the first song, which they tapped, did not play. */
    private fun told(granted: Boolean, missing: Boolean): List<String> {
        val process = ActivityManager.RunningAppProcessInfo("app", Process.myPid(), null)
        process.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
        val application = shadowOf(context as Application)
        if (granted) application.grantPermissions(LocalLibraryStore.audioPermission())
        else application.denyPermissions(LocalLibraryStore.audioPermission())
        // Without an activity on screen the messages stay in the waiting list, where they can be read.
        val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
        waiting.clear()
        (field("notices").get(SongPlayer) as FailureNotices).missingFile = songs[0].url.takeIf { missing }
        field("userStartedRequest").set(null, songs[0].url)
        try {
            fail(songs[0].url, networkFailure = false)
            assertEquals("the queue moves on", songs[1].url, SongPlayer.currentRequest)
            shadowOf(Looper.getMainLooper()).idle()
            return waiting.map { it.text }
        } finally {
            waiting.clear()
            field("userStartedRequest").set(null, null)
        }
    }

    private fun fail(query: String, networkFailure: Boolean) {
        SongPlayer::class.java.getDeclaredMethod(
            "failTerminallyOnMain",
            Context::class.java, String::class.java, Long::class.java, Boolean::class.java, Boolean::class.java,
        ).apply { isAccessible = true }.invoke(SongPlayer, context, query, token, true, networkFailure)
    }

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}
