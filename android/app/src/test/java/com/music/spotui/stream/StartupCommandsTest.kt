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

package com.music.spotui.stream

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.preference.PreferenceManager
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RestoredPlaybackSession
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.RestorePoint
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.tvsync.TvRemote
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Checks transport commands that arrive right after the stored playback session is restored at
 * start-up (see [SessionStartup]), as when a headset button, a widget or a paired phone starts
 * the playback service. The restore puts the whole stored session in place before it returns,
 * so the commands, a new selection and a pause act on it at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StartupCommandsTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    @Suppress("DEPRECATION")
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val restored = SongsModel(
        id = 901, title = "Restored song", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:restored", durationMs = 200_000,
    )
    private val following = SongsModel(
        id = 902, title = "Following song", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:following", durationMs = 200_000,
    )

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        installApplication()
        SongPlayer.appCtx = context
        reset()
    }

    @After
    fun tearDown() {
        reset()
        SongPlayer.appCtx = null
    }

    /**
     * H8: a headset press set to Next arrives right after the service restored the session. It
     * acts with the restored song in place.
     */
    @Test
    fun headsetNextRightAfterTheRestoreActsOnTheRestoredSong() {
        val state = CurrentSongState()
        val service = FakeService(state)
        Tune.service(service)
        restore(state)

        Controls.run(context, "next")
        assertEquals(listOf("skip forward=true title=Restored song"), service.calls)
    }

    /**
     * H8: a cold headset Play/Pause (the default single press) right after the restore resumes the
     * restored song instead of finding nothing to play.
     */
    @Test
    fun headsetPlayPauseRightAfterTheRestoreResumesTheRestoredSong() {
        val state = CurrentSongState()
        restore(state)

        Controls.run(context, "toggle")
        assertEquals("Restored song", state.title.value)
        assertEquals(restored.url, SongPlayer.currentRequest)
    }

    /** H8: a paired phone sends Play and then Pause right after the TV's restore; both run, in order. */
    @Test
    fun tvPlayThenPauseRightAfterTheRestoreKeepTheirOrder() {
        val state = CurrentSongState()
        restore(state)

        TvRemote.handle(context, JSONObject().put("cmd", "play"))
        TvRemote.handle(context, JSONObject().put("cmd", "pause"))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(restored.url, SongPlayer.currentRequest)
        // The pause applies to the request that Play started.
        assertEquals(songPlayerLong("currentRequestToken"), songPlayerLong("userPausedRequestToken"))
    }

    /**
     * H9: right after the restore the listener picks another song and pauses it. Nothing waits:
     * the pause applies to the new song at once.
     */
    @Test
    fun aSelectionAndAPauseRightAfterTheRestoreTakeEffectAtOnce() {
        val state = CurrentSongState()
        restore(state)

        SongPlayer.playSong("spotify:track:picked", context)
        SongPlayer.pause()

        assertEquals("spotify:track:picked", SongPlayer.currentRequest)
        assertEquals(songPlayerLong("currentRequestToken"), songPlayerLong("userPausedRequestToken"))
    }

    /** Restores the stored song with the entry after it as the whole queue. */
    private fun restore(state: CurrentSongState) {
        val session = RestoredPlaybackSession(
            song = restored, positionMs = 90_000L, queue = listOf(restored, following), songIndex = 0,
            spotifyContextKind = null, spotifyContextId = null, shuffle = false, trackRepeat = TrackRepeat.OFF,
        )
        SessionStartup.restore(context, state, load = { session })
        assertEquals("Restored song", state.title.value)
    }

    /** Stands in for the playback service's Next and Previous (see Tune.step). */
    class FakeService(private val state: CurrentSongState) : PlaybackCommands {
        val calls = ArrayList<String>()

        override fun skip(forward: Boolean) {
            calls += "skip forward=$forward title=${state.title.value}"
        }

        override fun previousSong() = Unit
        override fun handleSystemLike() = Unit
        override fun handleSystemShuffle(smart: Boolean) = Unit
        override fun refreshSystemMediaButtons() = Unit
    }

    private fun reset() {
        Tune.service(null)
        SongPlayer.currentRequest = ""
        songPlayerField("userPausedRequestToken").setLong(null, -1L)
        val point = songPlayerField("restorePoint").get(null) as RestorePoint
        point.clearStart()
        point.query = null
        point.positionMs = 0L
        prefs.edit().remove(RestorePoint.QUERY_KEY).remove(RestorePoint.POSITION_KEY).commit()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The session writer and the restore preferences fall back to [MyApplication.instance]. */
    private fun installApplication() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    private fun songPlayerField(name: String) =
        SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun songPlayerLong(name: String) = songPlayerField(name).getLong(null)
}
