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
package com.music.spotui.replay

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.replay.ui.ReplayStories
import com.music.spotui.replay.ui.ReplayStoryPage
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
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
import org.robolectric.shadows.ShadowChoreographer

/** The Replay story: which card is shown while time passes and the listener taps, holds and leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class ReplayStoriesTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private lateinit var view: ComposeView
    private var summary by mutableStateOf(replaySummary())
    private var shared: ReplayStoryPage? = null
    private var closed = false
    private var paused by mutableStateOf(false)

    /** Frames come with the test's own time; otherwise an animation runs to its end at once. */
    @Before
    fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(20))
    }

    @After
    fun tearDown() {
        controller.pause().stop().destroy()
    }

    @Test
    fun aStoryThatWasOutOfSightGoesOnWithItsCard() {
        show(ReplayStoryPage.MINUTES)
        pass(3_000)
        controller.pause().stop()
        pass(60_000)
        controller.restart().start().resume()
        pass(2_000)
        assertEquals(ReplayStoryPage.MINUTES, card())
    }

    /** The share sheet stood in front of the last card for a moment. */
    @Test
    fun theLastCardGoesOnFromWhereItWasHeld() {
        show(ReplayStoryPage.SUMMARY)
        pass(10_000)
        paused = true
        pass(20_000)
        paused = false
        pass(1_000)
        assertFalse(closed)
        pass(4_000)
        assertTrue(closed)
    }

    /** The genres of the artists arrive some seconds after the page was opened. */
    @Test
    fun aCardThatArrivesWhileTheStoryIsOpenLeavesItWhereItIs() {
        show(ReplayStoryPage.HABITS)
        summary = replaySummary(genres = listOf(replayEntry("pop", 1)))
        pass(500)
        assertEquals(ReplayStoryPage.HABITS, card())
        press(300f, 300f)
        assertFalse("closed before its last card", closed)
        assertEquals(ReplayStoryPage.SUMMARY, card())
        press(40f, 300f)
        press(40f, 300f)
        assertEquals(ReplayStoryPage.GENRES, card())
    }

    @Test
    fun aTapOnTheSideOfTheNextCardGoesOnInBothDirections() {
        for (direction in LayoutDirection.entries) {
            val leftToRight = direction == LayoutDirection.Ltr
            show(ReplayStoryPage.ARTISTS, direction)
            press(if (leftToRight) 300f else 40f, 300f)
            assertEquals("next, $direction", ReplayStoryPage.SONGS, card(direction))
            press(if (leftToRight) 40f else 300f, 300f)
            assertEquals("back, $direction", ReplayStoryPage.ARTISTS, card(direction))
        }
    }

    @Test
    fun theScreenStaysOnWhileTheStoryRunsByItself() {
        show(ReplayStoryPage.INTRO)
        assertTrue(keepsScreenOn(view))
    }

    private fun show(start: ReplayStoryPage, direction: LayoutDirection = LayoutDirection.Ltr) {
        runLeftoverComposeWork()
        view = ComposeView(GivenTexts(controller.get()))
        view.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                ReplayStories(summary, start, onClose = { closed = true }, onShare = { shared = it }, paused = paused)
            }
        }
        controller.get().setContentView(view, ViewGroup.LayoutParams(360, 640))
        pass(400)
    }

    /** The card on screen, as its share button names it. */
    private fun card(direction: LayoutDirection = LayoutDirection.Ltr): ReplayStoryPage? {
        shared = null
        press(if (direction == LayoutDirection.Ltr) 318f else 42f, 600f)
        return shared
    }

    private fun press(x: Float, y: Float) {
        val from = SystemClock.uptimeMillis()
        fun send(action: Int) = view.dispatchTouchEvent(MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, x, y, 0))
        send(MotionEvent.ACTION_DOWN)
        pass(40)
        send(MotionEvent.ACTION_UP)
        pass(400)
    }

    private fun keepsScreenOn(view: View): Boolean =
        view.keepScreenOn || view is ViewGroup && (0 until view.childCount).any { keepsScreenOn(view.getChildAt(it)) }

    private fun pass(ms: Long) = repeat((ms / 20).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
}
