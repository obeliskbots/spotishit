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
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks what the Previous button does with the current song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviousSongTest {

    @Test
    fun aSongStartsAgainAfterThreeSeconds() {
        assertFalse(PreviousSong.restarts(positionMs = 0L, durationMs = 200_000L))
        assertFalse(PreviousSong.restarts(positionMs = 3_000L, durationMs = 200_000L))
        assertTrue(PreviousSong.restarts(positionMs = 3_001L, durationMs = 200_000L))
    }

    @Test
    fun aLiveStationIsLeftForTheOneBefore() {
        assertFalse(PreviousSong.restarts(positionMs = 60_000L, durationMs = 0L))
        assertFalse(PreviousSong.restarts(positionMs = 60_000L, durationMs = -1L))
    }

    @Test
    fun theFirstSongOfAListStays() {
        val context = RuntimeEnvironment.getApplication()
        installApplication(context)
        val state = CurrentSongState()
        val songs = List(3) { song(it) }
        state.updateQueue(songs, null)
        state.updateSongState("", songs[0].title, songs[0].singer, false, songs[0].id, 0, songs[0].album)

        PlayerViewModel(state, AppRepository(Api(context))).playPreviousSong(state.queue.value, context)

        assertEquals(songs[0].id, state.songId.value)
        assertEquals(0, state.songIndex.value)
    }

    /** The song state saves through [MyApplication.instance]; the test context stands behind it. */
    private fun installApplication(context: Context) {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    private fun song(i: Int) = SongsModel(
        id = 8_000 + i,
        title = "Previous $i",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:previous$i",
        durationMs = 200_000,
    )
}
