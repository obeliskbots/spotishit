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

package com.music.spotui.ui.tv

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The Liked Songs button of the TV's Now Playing screen while the songs change. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class TvLikeButtonTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val canvas = Canvas(Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888))
    private lateinit var view: ComposeView

    private val song = SongsModel(id = 1, title = "Song", album = "", singer = "", coverUri = "", url = "https://open.spotify.com/track/1111111111111111111111", spotifyTrackId = "1111111111111111111111")
    private val episode = song.copy(id = 2, url = "episode:2222222222222222222222", spotifyTrackId = "")

    /** A window that is used with keys, where a button can have the focus. */
    private object Remote : InputModeManager {
        override val inputMode get() = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
    }

    private var shown by mutableStateOf<SongsModel?>(song)
    private val heart = FocusRequester()
    private val play = FocusRequester()
    private var heartFocused = false
    private var playFocused = false

    @Before
    fun start() {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view = ComposeView(controller.get())
        view.setParentCompositionContext(recomposer)
        view.setContent {
            CompositionLocalProvider(LocalInputModeManager provides Remote) {
                Column {
                    Box(Modifier.focusRequester(heart).onFocusChanged { heartFocused = it.hasFocus }) {
                        TvLikeButton(shown, liked = false, onLost = { play.requestFocus() }) {}
                    }
                    Box(Modifier.size(40.dp).focusRequester(play).onFocusChanged { playFocused = it.isFocused }.focusable())
                }
            }
        }
        controller.get().setContentView(view)
        settle()
    }

    @After
    fun stop() {
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
    }

    private fun settle() = repeat(30) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
        view.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 600, 600)
        view.draw(canvas)
    }

    private fun act(change: () -> Unit) {
        change()
        settle()
    }

    @Test
    fun theRemoteMovesToPlayWhenTheHeartGoes() {
        act { heart.requestFocus() }
        assertTrue("a song has the button", heartFocused)
        act { shown = episode }
        assertFalse("an episode has none", heartFocused)
        assertTrue(playFocused)
        act { shown = song }
        assertTrue("the remote stays where it is", playFocused)
    }

    @Test
    fun theRemoteStaysWhereItWasWhenTheHeartWasNotChosen() {
        assertEquals(false, playFocused)
        act { shown = episode }
        assertEquals(false, playFocused)
    }
}
