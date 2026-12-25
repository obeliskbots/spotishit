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

package com.music.spotui.ui.screens

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.data.api.Api
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.open
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The seek bar of Now Playing follows a seek made elsewhere while the song is paused, also after the song changed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SeekAfterSongChangeTest {
    private var at = 10_000L

    /** A paused player that stands at [at]. */
    private val engine = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
        when (method.name) {
            "getCurrentPosition" -> at
            "getDuration" -> 200_000L
            "getPlaybackState" -> Player.STATE_READY
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getCurrentTimeline" -> Timeline.EMPTY
            "getApplicationLooper" -> Looper.getMainLooper()
            "getMediaItemCount" -> 1
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            else -> when (method.returnType) {
                Boolean::class.java -> false
                Int::class.java -> 0
                Long::class.java -> 0L
                Float::class.java -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    private fun player(engine: ExoPlayer?) = SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }.set(null, engine)

    private fun visible(on: Boolean) = SpicyPerformance::class.java.getDeclaredField("visible").apply { isAccessible = true }.setBoolean(null, on)

    /** What a seek in the notification or on another device reports. */
    private fun seekElsewhere(position: Long) {
        at = position
        @Suppress("UNCHECKED_CAST")
        (SongPlayer::class.java.getDeclaredField("positionState").apply { isAccessible = true }.get(null) as MutableSharedFlow<Long>).tryEmit(position)
    }

    @Before
    fun showApp() {
        visible(true)
        player(engine)
    }

    @After
    fun hideApp() {
        visible(false)
        player(null)
    }

    @Test
    fun seekWhilePausedMovesTheBarOfTheSongShown() {
        val model = PlayerViewModel(CurrentSongState(), AppRepository(Api(RuntimeEnvironment.getApplication())))
        var song by mutableIntStateOf(1)
        var shown by mutableStateOf<SongProgress?>(null)
        PhoneWindow(411, 891).open({
            val playback = remember { PlayerPlayback(model) }
            val progress = remember(song) { SongProgress() }
            shown = progress
            FollowPlayback(model, song, playback, progress)
        }) {
            seekElsewhere(30_000L)
            settle()
            assertEquals(30_000L, shown?.position?.longValue)

            at = 0L
            song = 2
            Snapshot.sendApplyNotifications()
            settle()
            assertEquals(0L, shown?.position?.longValue)

            seekElsewhere(90_000L)
            settle()
            assertEquals(90_000L, shown?.position?.longValue)
        }
    }
}
