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
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Which sleep timer lets the current song blend into the next one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SleepTimerBlendTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state.updateQueue(listOf(song(1), song(2)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 0, "Album")
    }

    @After
    fun tearDown() {
        Tune.sleepMode = Tune.SLEEP_OFF
    }

    @Test
    fun theLastSongBeforeSleepDoesNotBlendIntoTheNext() {
        Tune.sleepMode = Tune.SLEEP_SONG
        assertEquals(0, SoundFx.fade(context, 12_000, state))
    }

    @Test
    fun aTimerInMinutesKeepsTheBlend() {
        Tune.sleepMode = Tune.SLEEP_TIMER
        assertEquals(12_000, SoundFx.fade(context, 12_000, state))
        Tune.sleepMode = Tune.SLEEP_OFF
        assertEquals(12_000, SoundFx.fade(context, 12_000, state))
    }

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'),
        durationMs = 200_000,
    )
}
