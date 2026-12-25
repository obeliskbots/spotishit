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

package com.music.spotui.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.api.Api
import com.music.spotui.di.CurrentSongState
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlaybackQueueUi
import com.music.spotui.ui.repository.AppRepository
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks "Add to queue" for a whole list of songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddAllToQueueTest {

    @Test
    fun aWholeListIsAddedInOrderAndRebuildsTheQueueOnce() {
        val context = RuntimeEnvironment.getApplication()
        installApplication(context)
        val state = CurrentSongState()
        val playing = songs(1, first = 0) + songs(1, first = 1)
        state.updateQueue(playing, null)
        val song = playing.first()
        state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, 0, song.album)
        val added = songs(300, first = 10)
        var rebuilt = 0
        val listener = PlaybackQueue.Listener { rebuilt++ }
        PlaybackQueue.listen(listener, true)
        shadowOf(Looper.getMainLooper()).idle()
        rebuilt = 0
        // Another test in the same process may have ended before its additions were announced.
        unannouncedField().setInt(null, 0)

        try {
            PlayerViewModel(state, AppRepository(Api(context))).addAllToQueue(added)
            assertEquals(added.size, unannounced())
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            PlaybackQueue.listen(listener, false)
        }

        assertEquals(
            listOf(playing[0].id) + added.map { it.id } + playing[1].id,
            state.queue.value.map { it.id },
        )
        assertEquals(1, rebuilt)
    }

    private fun unannounced(): Int = unannouncedField().getInt(null)

    private fun unannouncedField() =
        PlaybackQueueUi::class.java.getDeclaredField("unannounced").apply { isAccessible = true }

    /** The song state saves through [MyApplication.instance]; the test context stands behind it. */
    private fun installApplication(context: Context) {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    private fun songs(count: Int, first: Int): List<SongsModel> = List(count) { n ->
        val i = first + n
        SongsModel(
            id = 7_000 + i,
            title = "Add all $i",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:addall$i",
            durationMs = 200_000,
        )
    }
}
