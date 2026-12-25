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

package com.music.spotui.wear

import android.app.Application
import android.content.ContextWrapper
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.snapshots.Snapshot
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.MyApplication
import com.music.spotui.data.api.LikeQueue
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.wear.shared.WearProtocol
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Makes the bridge start as in a new process. All tests of a process share it, and each test has
 * a clock and an application of its own.
 */
internal fun forgetEarlierTests() {
    ReflectionHelpers.setField(WearBridge, "started", false)
    for (time in listOf("lastPublishAt", "pickRedirectUntil", "coverRetryAt", "speakerSince", "watchPositionAt")) {
        ReflectionHelpers.setField(WearBridge, time, 0L)
    }
}

/** What the phone does with the commands of a watch that plays the sound itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WearBridgeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val tokens = SpotifyTokenProvider.tokenSource
    private var published = DataMap()

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        LikeQueue.workerEnabled = false
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.success(SpotifyInternalToken("token", System.currentTimeMillis() + 3_600_000L)) }
        SpotifySession.changeSession(context, "watch-test", "")
        state.replaceQueueByUser(listOf(song(1), song(2)))
        state.updateSongState("", song(1).title, song(1).singer, false, 1, 0, "Album")
        SongPlayer.bindState(state)
        WearBridge.nowItem = object : NowItem {
            override suspend fun last(): PutDataMapRequest? = null
            override fun publish(item: PutDataMapRequest) {
                published = item.dataMap
            }
        }
        forgetEarlierTests()
        WearBridge.start(context)
        send(WearProtocol.Command.SPEAKER_WATCH)
    }

    @After
    fun stop() {
        WearBridge.setWatch(false)
        SpotifySession.changeSession(context, "", "")
        SpotifyTokenProvider.tokenSource = tokens
        LikeQueue.workerEnabled = true
    }

    @Test
    fun theHeartBelongsToTheSongTheWatchPlays() {
        send(WearProtocol.Command.WATCH_ENDED + 0)
        send(WearProtocol.Command.LIKE)
        assertTrue("the song on the watch", isSongLiked(context, "2"))
        assertTrue("the watch is told", published.getBoolean(WearProtocol.Now.LIKED))
        assertFalse("the song the phone stopped at", isSongLiked(context, "1"))
    }

    @Test
    fun repeatOnceEndsAfterTheWatchRepeatedTheSong() {
        state.setTrackRepeat(TrackRepeat.ONCE)
        send(WearProtocol.Command.WATCH_REPEATED)
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
    }

    @Test
    fun aSongWithoutACatalogIdIsFoundByItsNames() {
        val own = SongsModel(3, "Mein Lied", "Zuhause", "Ich", "", "content://media/7")
        val queue = listOf(song(1), own)
        assertEquals(song(1), WearBridge.requested(queue, mapOf("spotifyId" to song(1).spotifyTrackId)))
        assertEquals(own, WearBridge.requested(queue, mapOf("title" to "Mein Lied", "artist" to "Ich", "album" to "Zuhause")))
        assertNull(WearBridge.requested(queue, mapOf("title" to "Mein Lied", "artist" to "Du", "album" to "Zuhause")))
    }

    @Test
    fun aPausedPhoneWithADarkDisplayIsNotAskedAgainUntilSomethingChanges() {
        val main = shadowOf(Looper.getMainLooper())
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        send(WearProtocol.Command.SPEAKER_PHONE + "1:0")
        state.updateSongState("", song(1).title, song(1).singer, false, 1, 0, "Album")
        WearBridge.ensure(context)
        main.idleFor(Duration.ofMinutes(2))
        assertTrue("nothing is left to look for", WearBridge.isResting)

        state.updateSongState("", song(2).title, song(2).singer, false, 2, 1, "Album")
        Snapshot.sendApplyNotifications()
        main.idle()
        assertFalse("another song is shown on the watch", WearBridge.isResting)

        main.idleFor(Duration.ofMinutes(2))
        assertTrue(WearBridge.isResting)
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        WearHook.playbackChanged()
        main.idle()
        assertFalse("a word from the player ends the rest", WearBridge.isResting)
    }

    private fun song(id: Int) =
        SongsModel(id, "Track $id", "Album", "Someone", "", "https://open.spotify.com/track/111111111111111111111$id", "111111111111111111111$id")

    private fun send(command: String) {
        WearBridge.onCommand(command)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
