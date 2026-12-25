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
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The queue row of a song that the list holds more than once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QueueRowTest {
    private val state = CurrentSongState()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, RuntimeEnvironment.getApplication())
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    @Test
    fun theSelectedRowIsTakenOfASongThatIsInTheListTwice() {
        state.updateQueue(listOf(song(1), song(2), song(3), song(1), song(4)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 3, "Album")
        assertEquals(3, state.currentRow())
        assertEquals(3, state.rowOf(song(1).url))
        assertEquals(1, state.rowOf(song(2).url))
        assertEquals(-1, state.rowOf(song(9).url))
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
