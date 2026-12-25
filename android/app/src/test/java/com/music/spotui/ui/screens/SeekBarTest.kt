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
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The seek bar of Now Playing while the song is paused. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class SeekBarTest {
    private val token = SongPlayer::class.java.getDeclaredField("currentRequestToken").apply { isAccessible = true }

    @Before
    fun aPausedSong() {
        SongPlayer.appCtx = RuntimeEnvironment.getApplication()
        SongPlayer.registerSongs(listOf(SONG))
        SongPlayer.currentRequest = SONG.url
        SongPlayer.pause()
    }

    @After
    fun noSong() {
        SongPlayer.currentRequest = ""
        shadowOf(Looper.getMainLooper()).idle()
        SongPlayer.appCtx = null
    }

    @Test
    fun aSeekLeavesAPausedSongPaused() {
        val picked = mutableListOf<Float>()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val bar = ComposeView(controller.get()).apply {
            setContent {
                PlayerPlaybackProgress(
                    position = mutableLongStateOf(0),
                    duration = mutableLongStateOf(SONG.durationMs.toLong()),
                    playbackLoading = false,
                    playbackRebuffering = false,
                    onShown = {},
                    onSeekFraction = picked::add,
                )
            }
        }
        controller.get().setContentView(bar, ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT))
        pass(100)
        val before = token.getLong(null)

        // The bar lies below 14 dp of space and is 18 dp high.
        tap(bar, WIDTH / 2f, 46f)

        assertEquals("one seek to the middle", listOf(0.5f), picked.map { Math.round(it * 20) / 20f })
        assertEquals("no start was asked for", before, token.getLong(null))
        controller.pause().stop().destroy()
    }

    private fun tap(view: View, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
            pass(200)
        }
    }

    private fun pass(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))

    private companion object {
        const val WIDTH = 800
        const val TRACK = "0eeeeeeeeeeeeeeeeeeeee"
        val SONG = SongsModel(
            id = 43,
            title = "Paused",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:$TRACK",
            spotifyTrackId = TRACK,
            durationMs = 200_000,
        )
    }
}
