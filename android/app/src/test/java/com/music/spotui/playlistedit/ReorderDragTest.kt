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

package com.music.spotui.playlistedit

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.runLeftoverComposeWork
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** Moves a song of the Edit playlist page by its handle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class ReorderDragTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private var order by mutableStateOf(
        listOf("a", "b", "c", "d").map { PlaylistEdit.OrderItem(it, it, "Song $it", "Artist", "") },
    )
    private lateinit var page: ComposeView
    private var starts = 0
    private var ends = 0

    @Before
    fun show() {
        // Frames follow the test's clock; otherwise a held row asks for the next frame without end.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        runLeftoverComposeWork()
        controller.setup()
        page = ComposeView(controller.get())
        controller.get().setContentView(page)
        page.setContent {
            ReorderList(
                order = order,
                picked = null,
                onTap = {},
                onMove = { from, to -> order = order.toMutableList().apply { add(to, removeAt(from)) } },
                onRemove = {},
                onDragStart = { starts++ },
                onDragEnd = { ends++ },
            )
        }
        idle(100)
        val width = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY)
        page.measure(width, height)
        page.layout(0, 0, 400, 700)
        idle(200)
    }

    @After
    fun close() {
        controller.pause().stop().destroy()
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /**
     * The row starts to move as soon as it is held, and the handle under the finger takes over with
     * the first quick movement. The row stays in the hand then.
     */
    @Test
    fun aHeldHandleMovesItsSong() {
        val down = SystemClock.uptimeMillis()
        var y = 32f
        fun send(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 372f, y, 0)
            page.dispatchTouchEvent(event)
            event.recycle()
            idle(40)
        }
        send(MotionEvent.ACTION_DOWN)
        // Compose waits for a long press on the real clock, which can take longer on a busy computer.
        val latest = System.nanoTime() + 10_000_000_000L
        while (starts == 0 && System.nanoTime() < latest) {
            Thread.sleep(10)
            idle(10)
        }
        assertEquals("held", 1, starts)
        y += 30f
        repeat(16) {
            send(MotionEvent.ACTION_MOVE)
            y += 10f
        }
        send(MotionEvent.ACTION_UP)
        idle(500)
        assertNotEquals("a", order.first().uid)
        assertEquals(setOf("a", "b", "c", "d"), order.map { it.uid }.toSet())
        assertEquals("put down once", 1, ends)
    }
}
