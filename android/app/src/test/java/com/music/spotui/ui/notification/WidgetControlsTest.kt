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

package com.music.spotui.ui.notification

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.media3.common.Player
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.TrackRepeat
import com.music.spotui.stream.PlaybackCommands
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.widget.WidgetCommands
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks where the buttons of a home screen widget lead. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetControlsTest {
    private val asked = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val state = CurrentSongState()
    private var sessionPlayer: Player? = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        asked += "player.${method.name}"
        null
    } as Player

    private val commands = object : PlaybackCommands {
        override fun skip(forward: Boolean) { asked += if (forward) "next" else "previous" }
        override fun previousSong() { asked += "previous song" }
        override fun handleSystemLike() { asked += "like" }
        override fun handleSystemShuffle(smart: Boolean) { asked += if (smart) "smart shuffle" else "shuffle" }
        override fun refreshSystemMediaButtons() { asked += "refresh" }
    }

    private val controls = WidgetControls(
        RuntimeEnvironment.getApplication(),
        scope,
        state,
        AppRepository(Api(RuntimeEnvironment.getApplication())),
        commands,
        skipToRow = { row -> asked += "row $row" },
        sessionPlayer = { sessionPlayer },
    )

    @Before
    fun setUp() = state.replaceQueueByUser((1..3).map { song(it) })

    @After
    fun tearDown() {
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun song(id: Int) = SongsModel(id, "Song $id", "Album", "Artist", "", "spotify:track:$id", durationMs = 200_000)

    private fun press(action: String, id: String? = null) = controls.handle(
        Bundle().apply {
            putString(WidgetCommands.EXTRA_ACTION, action)
            putString(WidgetCommands.EXTRA_ID, id)
        },
    )

    /** Sets the shown state directly: the state itself shows a song as playing only while a real player holds it. */
    @Suppress("UNCHECKED_CAST")
    private fun showAsPlaying() {
        val shown = CurrentSongState::class.java.getDeclaredField("_playingState").apply { isAccessible = true }
        (shown.get(state) as MutableState<Boolean>).value = true
    }

    @Test
    fun theServiceIsAskedForWhatItsOwnButtonsDo() {
        listOf(WidgetCommands.NEXT, WidgetCommands.PREVIOUS, WidgetCommands.LIKE, WidgetCommands.SHUFFLE).forEach { press(it) }
        assertEquals(listOf("next", "previous", "like", "shuffle"), asked)
    }

    @Test
    fun playAndPauseGoToThePlayerOfTheSession() {
        press(WidgetCommands.TOGGLE)
        showAsPlaying()
        press(WidgetCommands.TOGGLE)
        assertEquals(listOf("player.play", "player.pause"), asked)
    }

    @Test
    fun aQueuedSongIsPlayedFromItsRow() {
        press(WidgetCommands.SKIP_TO, "3")
        press(WidgetCommands.SKIP_TO, "1:2")
        assertEquals(listOf("row 2", "row 1"), asked)
    }

    @Test
    fun repeatStepsOn() {
        val before: TrackRepeat = state.trackRepeat.value
        press(WidgetCommands.REPEAT)
        assertNotEquals(before, state.trackRepeat.value)
        assertEquals(emptyList<String>(), asked)
    }
}
