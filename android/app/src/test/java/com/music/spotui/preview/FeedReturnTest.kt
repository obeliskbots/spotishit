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
package com.music.spotui.preview

import android.app.Application
import android.os.Looper
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.runLeftoverComposeWork
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The feed after it was out of sight long enough for its players to be let go. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class FeedReturnTest {
    /** Records what the page asks of a video player. */
    private class VideoPlayer(private val position: Long) {
        var view: SurfaceView? = null
        var item: MediaItem? = null
        var startedAt = -1L
        val listeners = ArrayList<Player.Listener>()
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
            when (method.name) {
                "setVideoSurfaceView" -> view = args[0] as SurfaceView
                "clearVideoSurfaceView" -> if (view === args[0]) view = null
                "setMediaItem" -> {
                    item = args[0] as MediaItem
                    startedAt = args.getOrNull(1) as? Long ?: 0L
                }
                "clearMediaItems" -> item = null
                "getCurrentMediaItem" -> return@newProxyInstance item
                "getCurrentPosition" -> return@newProxyInstance position
                "addListener" -> listeners += args[0] as Player.Listener
                "removeListener" -> listeners -= args[0] as Player.Listener
                "equals" -> return@newProxyInstance self === args[0]
                "hashCode" -> return@newProxyInstance System.identityHashCode(self)
                "toString" -> return@newProxyInstance "player"
            }
            null
        } as ExoPlayer
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    @Test
    fun theNextVideoPlayerDrawsOnThePageAndGoesOnFromThere() {
        val first = VideoPlayer(position = 2_400L)
        val second = VideoPlayer(position = 0L)
        var player by mutableStateOf(first.player)
        var shown = false
        runLeftoverComposeWork()
        val app = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        app.get().setContent { CanvasVideo(player, "https://example.org/canvas.mp4") { shown = it } }
        settle()
        first.listeners.forEach { it.onRenderedFirstFrame() }
        settle()
        assertTrue(shown)

        app.pause().stop()
        player = second.player
        settle()
        app.start().resume()
        settle()
        assertTrue("the next player has a surface", second.view?.isAttachedToWindow == true)
        assertEquals(2_400L, second.startedAt)
        app.pause().stop().destroy()
    }

    @Test
    fun theClipGoesOnFromWhereItStood() {
        val scope = CoroutineScope(Dispatchers.Main)
        val audio = ReelAudio(RuntimeEnvironment.getApplication(), scope)
        // Nothing answers at this address of the computer itself, so the test needs no network.
        val clip = ReelAudio.Target("a", "http://127.0.0.1:1/a.mp3")
        val next = ReelAudio.Target("b", "http://127.0.0.1:1/b.mp3")
        audio.arrange(clip, listOf(next), emptyList(), emptyList(), false)
        audio.playerOf("a").seekTo(12_000)
        audio.playerOf("b").seekTo(5_000)
        audio.rest()
        audio.arrange(clip, listOf(next), emptyList(), emptyList(), false)
        assertEquals(12_000L, audio.playerOf("a").currentPosition)
        assertEquals(0L, audio.playerOf("b").currentPosition)

        // Once another song was on screen, the clip starts from its beginning again.
        audio.rest()
        audio.arrange(next, emptyList(), emptyList(), emptyList(), false)
        audio.arrange(clip, emptyList(), emptyList(), emptyList(), false)
        assertEquals(0L, audio.playerOf("a").currentPosition)
        audio.release()
        scope.cancel()
    }

    private fun ReelAudio.playerOf(id: String): ExoPlayer {
        val slots = ReelAudio::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(this) as List<*>
        val slot = slots.first { it!!.javaClass.getMethod("getId").invoke(it) == id }!!
        return slot.javaClass.getMethod("getPlayer").invoke(slot) as ExoPlayer
    }
}
