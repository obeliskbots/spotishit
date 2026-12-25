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
import android.app.Notification
import android.app.NotificationManager
import android.os.Process
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.stream.PluginRoutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks what the listener learns of a song that could not be played while the app is not on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FailureNoticesTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager get() = app.getSystemService(NotificationManager::class.java)
    private val notices = FailureNotices(
        songOf = { null },
        pinOf = { _, _, _ -> PluginRoutes.Pin.None },
        playWithoutPin = { error("nothing was chosen") },
    )

    @Before
    fun setUp() {
        val process = ActivityManager.RunningAppProcessInfo("app", Process.myPid(), null)
        process.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
        shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
    }

    private fun shown(): Pair<String, String> {
        val only = shadowOf(manager).allNotifications.single()
        assertEquals("Playback problems", manager.getNotificationChannel(only.channelId).name)
        return only.text(Notification.EXTRA_TITLE) to only.text(Notification.EXTRA_TEXT)
    }

    private fun Notification.text(part: String) = extras.getCharSequence(part)?.toString().orEmpty()

    @Test
    fun aLaterFailureTakesThePlaceOfTheFirst() {
        notices.showCouldNotPlay(app, "spotify:track:1", "First song")
        assertEquals("Couldn't play this track" to "First song", shown())

        notices.showCouldNotPlay(app, "spotify:track:2", "")
        assertEquals("Couldn't play this track" to "Spotishit", shown())
    }

    @Test
    fun aRateLimitSaysHowLongItLasts() {
        notices.postRateLimit(app, "Song", 90, waitingToRetry = true)
        assertEquals("Direct playback rate-limited" to "Song — Retrying in 1m 30s", shown())

        notices.postRateLimit(app, "", 120, waitingToRetry = false)
        assertEquals("Try again in 2m or switch to another extension", shown().second)

        notices.postRateLimit(app, "", 0, waitingToRetry = true)
        assertEquals("Waiting to retry", shown().second)
    }

    @Test
    fun withoutAnAccountAndAnExtensionTheMessageLeadsToTheExtensions() = runBlocking {
        val process = ActivityManager.RunningAppProcessInfo("app", Process.myPid(), null)
        process.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
        ActivityManager.getMyMemoryState(ActivityManager.RunningAppProcessInfo())

        assertEquals(ExtensionEvent.NoSource, eventOf { notices.showCouldNotPlay(app, TRACK, "Song") })
        assertEquals(
            "no extension helps against a missing connection",
            ExtensionEvent.PlaybackUnavailable,
            eventOf { notices.showCouldNotPlay(app, TRACK, "Song", offline = true) },
        )

        app.getSharedPreferences("spotify_session", 0).edit().putString("sp_dc", "session").commit()
        assertEquals(ExtensionEvent.PlaybackUnavailable, eventOf { notices.showCouldNotPlay(app, TRACK, "Song") })
    }

    private suspend fun eventOf(work: () -> Unit): ExtensionEvent = coroutineScope {
        val event = async(start = CoroutineStart.UNDISPATCHED) { ExtensionEvents.events.first() }
        work()
        event.await()
    }

    @Test
    fun aReasonIsUsedOnce() {
        notices.serverFailure = "server:com.example.library/1" to "Sign in again"
        notices.pinnedFailure = "spotify:track:1" to "No stream"
        notices.showCouldNotPlay(app, "server:com.example.library/1", "Song")
        notices.showCouldNotPlay(app, "spotify:track:1", "Song")
        assertNull(notices.serverFailure)
        assertNull(notices.pinnedFailure)
    }

    private companion object {
        const val TRACK = "https://open.spotify.com/track/1111111111111111111111"
    }
}
