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

import android.graphics.Bitmap
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/**
 * Pulls a page down that is built as Now Playing is: a list whose first item holds the covers, which
 * also swipe sideways, and the controls, followed by a card that takes touches itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class PlayerPullGestureTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val list = LazyListState()
    private val covers = PagerState(currentPage = 1) { 3 }
    private lateinit var page: ComposeView
    private lateinit var pull: PlayerPull
    private var closed = 0
    private var closedAt = -1f
    private var toldAtClose: String? = null
    private val below = Below()

    /** Remembers what it is told, and is seen only when a test says so. */
    private class Below : PageBelow {
        override var seen = false
        override var picture: ImageBitmap? = null
        val told = mutableListOf<String>()
        override fun touched() { told += "touched" }
        override fun rest() { told += "rest" }
        override fun uncovered() { told += "uncovered" }
    }

    @Before
    fun show() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        runLeftoverComposeWork()
        controller.setup()
        open()
        layOut()
    }

    private fun open() {
        page = ComposeView(controller.get())
        controller.get().setContentView(page)
        page.setContent {
            pull = rememberPlayerPull(enabled = true, below = below) {
                closed++
                closedAt = pull.offset
                toldAtClose = below.told.lastOrNull()
                true
            }
            Box(Modifier.fillMaxSize().pulledBy(pull)) {
                LazyColumn(Modifier.fillMaxSize().pullsDown(pull), state = list) {
                    item {
                        Column(Modifier.fillMaxWidth()) {
                            HorizontalPager(covers, Modifier.fillMaxWidth().height(400.dp)) {
                                Box(Modifier.fillMaxSize().clickable { })
                            }
                            Box(Modifier.fillMaxWidth().height(200.dp).clickable { })
                        }
                    }
                    item {
                        AndroidView({ FrameLayout(it).apply { isClickable = true } }, Modifier.fillMaxWidth().height(600.dp))
                    }
                }
            }
        }
    }

    private fun layOut() {
        idle(100)
        page.measure(exactly(400), exactly(700))
        page.layout(0, 0, 400, 700)
        idle(200)
    }

    @After
    fun close() {
        controller.pause().stop().destroy()
    }

    @Test
    fun aPullOnTheCoverCloses() {
        drag(200f, 200f, dy = 30f)
        assertEquals(1, closed)
        assertEquals("the song stays", 1, covers.currentPage)
    }

    @Test
    fun aSlantedPullOnTheCoverCloses() {
        drag(150f, 150f, dx = 12f, dy = 30f)
        assertEquals(1, closed)
        assertEquals(1, covers.currentPage)
    }

    @Test
    fun aShortQuickPullCloses() {
        drag(200f, 200f, dy = 25f, steps = 4, stepMs = 8)
        assertEquals(1, closed)
    }

    @Test
    fun aPullOnTheControlsCloses() {
        drag(200f, 500f, dy = 25f, steps = 7)
        assertEquals("controls", 1, closed)
    }

    @Test
    fun aPullOnTheCardBelowCloses() {
        drag(200f, 620f, dy = 10f, steps = 8, stepMs = 8)
        assertEquals(1, closed)
    }

    @Test
    fun aSwipeSidewaysOnlyChangesTheSong() {
        drag(300f, 200f, dx = -30f, dy = 6f)
        assertEquals(0, closed)
        assertEquals(2, covers.currentPage)
        assertEquals(0f, pull.offset, 0f)
    }

    @Test
    fun aScrolledPageScrollsBackFirst() {
        drag(200f, 600f, dy = -30f)
        assertTrue("scrolled", list.firstVisibleItemScrollOffset > 0 || list.firstVisibleItemIndex > 0)
        drag(200f, 100f, dy = 50f, steps = 11)
        assertEquals("this drag scrolled the page", 0, closed)
        assertEquals(0, list.firstVisibleItemIndex)
        drag(200f, 200f, dy = 30f)
        assertEquals("the next one closes", 1, closed)
    }

    @Test
    fun aPullTakenBackStaysOpen() {
        val down = SystemClock.uptimeMillis()
        val way = listOf(200f, 240f, 280f, 320f, 360f, 330f, 300f, 270f, 240f, 220f)
        way.forEachIndexed { i, y -> send(down, if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, 200f, y); idle(16) }
        send(down, MotionEvent.ACTION_UP, 200f, way.last())
        idle(600)
        assertEquals(0, closed)
        assertEquals("back in its place", 0f, pull.offset, 0.5f)
    }

    /** 100 pixels a second are less than a flick, which begins at 125 here, though the page has moved as well. */
    @Test
    fun aSlowShortPullGoesBack() {
        drag(200f, 200f, dy = 1.6f, steps = 60)
        assertEquals(0, closed)
        assertEquals("back in its place", 0f, pull.offset, 0f)
    }

    @Test
    fun aPageWithNothingSeenBelowIsLeftAtOnce() {
        drag(200f, 200f, dy = 30f)
        assertTrue("$closedAt", closedAt in 100f..400f)
    }

    @Test
    fun aPageThatUncoversAnotherOneSlidesAwayBeforeItIsLeft() {
        below.seen = true
        drag(200f, 200f, dy = 30f)
        assertEquals(1, closed)
        assertEquals("out of sight", 700f, closedAt, 0.5f)
        assertEquals("the picture can stay over the page until that one is drawn", "uncovered", toldAtClose)
    }

    @Test
    fun whatLiesBelowIsKeptOnlyWhileThePageIsTouchedOrMoves() {
        below.seen = true
        drag(200f, 200f, steps = 1)
        assertEquals(listOf("touched", "rest"), below.told)
        drag(200f, 200f, dy = 12f, steps = 6, stepMs = 100)
        assertEquals("back in its place", 0f, pull.offset, 0f)
        assertEquals(listOf("touched", "rest", "touched", "rest"), below.told)
        assertEquals(0, closed)
        assertEquals(false, PlayerPull.pulled)
    }

    @Test
    fun theArrowAndBackLetThePageSlideAway() {
        below.seen = true
        pull.leave()
        assertTrue("on its way", pull.closing && PlayerPull.pulled)
        repeat(30) { idle(16) }
        assertEquals(1, closed)
        assertEquals("out of sight", 700f, closedAt, 0.5f)
    }

    @Test
    fun theArrowAndBackLeaveAPageWithNothingSeenBelowAtOnce() {
        pull.leave()
        assertEquals(1, closed)
        assertEquals(0f, closedAt, 0f)
    }

    @Test
    fun aPageRisesOverThePageItIsOpenedFrom() {
        inWindowSize()
        below.picture = picture(page.width, page.height)
        open()
        repeat(3) { idle(16) }
        assertTrue("on its way: ${pull.offset}", pull.offset > 0f && PlayerPull.pulled)
        repeat(30) { idle(16) }
        assertEquals("in its place", 0f, pull.offset, 0f)
        assertEquals(false, PlayerPull.pulled)
        assertEquals("rest", below.told.last())
    }

    @Test
    fun aPageOpenedInAnotherSizeIsInItsPlaceAtOnce() {
        inWindowSize()
        below.picture = picture(page.width - 88, page.height)
        open()
        repeat(3) { idle(16) }
        assertEquals(0f, pull.offset, 0f)
        assertEquals(false, PlayerPull.pulled)
    }

    /** Lays the page out as large as its window does, which is the size it opens in. */
    private fun inWindowSize() {
        page.requestLayout()
        repeat(3) { idle(16) }
    }

    private fun picture(width: Int, height: Int) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

    private fun drag(x: Float, y: Float, dx: Float = 0f, dy: Float = 0f, steps: Int = 12, stepMs: Long = 16) {
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, x, y)
        for (step in 1..steps) {
            idle(stepMs)
            send(down, MotionEvent.ACTION_MOVE, x + dx * step, y + dy * step)
        }
        send(down, MotionEvent.ACTION_UP, x + dx * steps, y + dy * steps)
        // An animation gets one frame in each of these steps, and only one in a single long wait.
        repeat(75) { idle(16) }
    }

    private fun send(down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        page.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}
