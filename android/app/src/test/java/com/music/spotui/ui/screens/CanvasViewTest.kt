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

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import com.music.spotui.lyrics.ResourceMedia
import com.music.spotui.lyrics.SpicyPerformance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CanvasViewTest {
    private val calls = mutableListOf<String>()
    private var size = VideoSize.UNKNOWN
    private var listener: Player.Listener? = null

    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { self, method, args ->
        calls += method.name
        when (method.name) {
            "getVideoSize" -> size
            "getPlaybackState" -> Player.STATE_READY
            "getCurrentPosition" -> 0L
            "addListener" -> { listener = args[0] as Player.Listener; null }
            "equals" -> self === args[0]
            else -> null
        }
    } as Player

    private val view = CanvasView(RuntimeEnvironment.getApplication())

    /** The left, top, right and bottom edge of the picture in a view of 1000 x 2000. */
    private fun edges(): List<Int> {
        view.measure(makeMeasureSpec(1000, EXACTLY), makeMeasureSpec(2000, EXACTLY))
        view.layout(0, 0, 1000, 2000)
        return with(view.surface) { listOf(left, top, right, bottom) }
    }

    @Test
    fun thePictureFillsTheViewInItsOwnProportions() {
        assertEquals("nothing is known about the video", listOf(0, 0, 1000, 2000), edges())
        size = VideoSize(720, 1280)
        view.setPlayer(player)
        assertEquals("wider than the view", listOf(-62, 0, 1063, 2000), edges())
        listener!!.onVideoSizeChanged(VideoSize(500, 1250))
        assertEquals("taller than the view", listOf(0, -250, 1000, 2250), edges())
        listener!!.onVideoSizeChanged(VideoSize.UNKNOWN)
        assertEquals("a stopped player keeps the shape", listOf(0, -250, 1000, 2250), edges())
    }

    /** Shows [player] in an activity whose window counts as seen. */
    private fun shown(): CanvasView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        val canvas = CanvasView(activity)
        activity.setContentView(canvas)
        shadowOf(Looper.getMainLooper()).idle()
        // Robolectric leaves the window of an activity at GONE for its views.
        val window = ReflectionHelpers.getField<Any>(canvas, "mAttachInfo")
        ReflectionHelpers.setField(window, "mWindowVisibility", View.VISIBLE)
        SpicyPerformance::class.java.getDeclaredField("visible").apply { isAccessible = true }.setBoolean(null, true)
        SpicyPerformance::class.java.getDeclaredField("interactive").apply { isAccessible = true }.setBoolean(null, true)
        ResourceMedia.bind(canvas, player)
        canvas.setPlayer(player)
        return canvas
    }

    private fun after(seconds: Long): List<String> {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        return calls.filter { it == "setPlayWhenReady" || it == "stop" || it == "prepare" || it == "clearVideoSurfaceView" }.also { calls.clear() }
    }

    @Test
    fun aVideoRestsUnderAPageWithItsPictureAndGoesOnAfterwards() {
        val canvas = shown()
        assertEquals("the page is open", emptyList<String>(), after(3))
        canvas.covered = true
        assertEquals("another page covers it", listOf("setPlayWhenReady"), after(10))
        canvas.covered = false
        assertEquals("it is seen again", listOf("setPlayWhenReady"), after(1))
        ResourceMedia.unbind(player)
    }

    @Test
    fun theNextVideoOfAHiddenViewIsPreparedOnceItIsSeen() {
        val canvas = shown()
        after(1)
        assertTrue("a video that is seen goes on at once", ResourceMedia.follow(player))
        canvas.visibility = View.INVISIBLE
        assertEquals("a hidden one stops", listOf("setPlayWhenReady", "clearVideoSurfaceView", "stop"), after(6))
        assertFalse("the next one waits", ResourceMedia.follow(player))
        assertEquals(emptyList<String>(), after(6))
        canvas.visibility = View.VISIBLE
        assertEquals("it is seen again", listOf("prepare", "setPlayWhenReady"), after(2))
        ResourceMedia.unbind(player)
    }

    @Test
    fun aPlayerIsLetGoCompletely() {
        // ResourceMedia releases the surface of a hidden Canvas through this name.
        val setPlayer = view.javaClass.getMethod("setPlayer", Player::class.java)
        setPlayer.invoke(view, player)
        setPlayer.invoke(view, null)
        assertEquals(
            listOf("setVideoSurfaceView", "getVideoSize", "addListener", "removeListener", "clearVideoSurfaceView"),
            calls.filter { it != "equals" },
        )
    }
}
