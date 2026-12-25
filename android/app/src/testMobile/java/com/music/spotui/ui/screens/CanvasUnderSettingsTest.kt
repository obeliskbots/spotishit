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
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.compose.rememberNavController
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy

/** Settings hides the page below it, where the Now Playing pane of a tablet plays on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CanvasUnderSettingsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()

    /** A video that never draws a frame. */
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
        when (method.name) {
            "getVideoSize" -> VideoSize.UNKNOWN
            "getPlaybackState" -> Player.STATE_BUFFERING
            "getCurrentPosition" -> 0L
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            else -> null
        }
    } as ExoPlayer

    @Before
    fun prepare() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        val song = SongsModel(id = 7, title = "Song", album = "Album", singer = "Artist", coverUri = "", url = "spotify:track:1", durationMs = 200_000)
        state.updateQueue(listOf(song), null)
        state.updateSongState("", song.title, song.singer, false, song.id, 0, "A playlist")
    }

    @Test
    fun aSongThatBeginsUnderSettingsKeepsItsCanvas() {
        val canvas = CanvasPreload()
        lateinit var activity: ComponentActivity
        val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        ViewModelProvider(owner, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(app))) } })[PlayerViewModel::class.java]
        val page: @Composable (ComponentActivity) -> Unit = {
            activity = it
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { PlayerScreen(rememberNavController(), canvas) }
        }
        PhoneWindow(411, 891).open(page) {
            val window = activity.window.decorView
            // Robolectric leaves the window of an activity at GONE for its views.
            ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(window, "mAttachInfo"), "mWindowVisibility", View.VISIBLE)
            window.visibility = View.INVISIBLE
            pass(1_000)
            canvas.url = CANVAS
            canvas.resolved = true
            canvas.player = player
            // The wait for a first frame runs in real time here: 1 s, or 2.5 s on small phones.
            until { canvas.declined != null }
            assertNull("a hidden video draws no frame", canvas.declined)
            window.visibility = View.VISIBLE
            until { canvas.declined != null }
            assertEquals("one that is seen has a time limit", CANVAS, canvas.declined)
        }
    }

    private companion object {
        const val CANVAS = "https://example.com/canvas.mp4"
    }
}
