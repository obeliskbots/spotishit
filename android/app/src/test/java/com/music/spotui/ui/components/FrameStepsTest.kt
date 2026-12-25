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

package com.music.spotui.ui.components

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.coroutines.CoroutineContext

/** The shared clock on a dispatcher without a timer of its own, as the one is that Compose runs animations on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FrameStepsTest {
    private val looper = shadowOf(Looper.getMainLooper())
    private val drawn = mutableListOf<Long>()

    private fun animate(periodMs: Long) = CoroutineScope(MainQueue() + Display()).launch {
        while (true) awaitFrameStep(periodMs) { drawn += SystemClock.uptimeMillis() }
    }

    @Test
    fun everyStepIsDrawnInTheFrameAfterIt() {
        val animation = animate(FRAME_STEP_MS)
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 30))
        animation.cancel()
        assertTrue("${drawn.size} frames", drawn.size in 28..31)
        assertTrue(drawn.toString(), drawn.all { it % FRAME_STEP_MS <= 17L })
    }

    @Test
    fun aLongerPeriodDrawsLess() {
        val animation = animate(2 * FRAME_STEP_MS)
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 30))
        animation.cancel()
        assertTrue("${drawn.size} frames", drawn.size in 14..16)
    }

    @Test
    fun nothingIsDrawnAfterTheAnimationEnded() {
        val animation = animate(FRAME_STEP_MS)
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 5))
        animation.cancel()
        val before = drawn.size
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 10))
        assertEquals(before, drawn.size)
    }

    @Test
    fun aVideoIsToldWhenAPageCoversItsWindow() {
        val told = mutableListOf<Boolean>()
        val below = CoroutineScope(MainQueue() + Display())
        below.launch { watchCovered(told::add) }
        looper.idle()
        val page = CoroutineScope(MainQueue() + Display())
        val opened = page.launch { coverWindowsBelow() }
        looper.idleFor(Duration.ofMillis(500))
        assertEquals("the page still comes in", listOf(false), told)
        looper.idleFor(Duration.ofMillis(200))
        assertEquals(listOf(false, true), told)
        opened.cancel()
        looper.idle()
        assertEquals(listOf(false, true, false), told)
        below.cancel()
    }

    /** As when the DJ is opened for the first time: its page and the set-up over it open together. */
    @Test
    fun whatMovesUnderAPageRestsUntilThatCloses() {
        val animation = animate(FRAME_STEP_MS)
        val page = CoroutineScope(MainQueue() + Display())
        val pageDrawn = mutableListOf<Long>()
        page.launch { while (true) awaitFrameStep { pageDrawn += it } }
        val setUp = CoroutineScope(MainQueue() + Display())
        val setUpDrawn = mutableListOf<Long>()
        setUp.launch { while (true) awaitFrameStep { setUpDrawn += it } }
        looper.idleFor(Duration.ofMillis(100))
        page.launch { coverWindowsBelow() }
        val opened = setUp.launch { coverWindowsBelow() }
        fun framesInASecond(): List<Int> {
            val each = listOf(drawn, pageDrawn, setUpDrawn)
            looper.idleFor(Duration.ofSeconds(1))
            each.forEach { it.clear() }
            looper.idleFor(Duration.ofSeconds(1))
            return each.map { it.size }
        }

        val (below, covered, top) = framesInASecond()
        assertEquals(listOf(0, 0), listOf(below, covered))
        assertTrue("$top frames", top in 28..31)

        opened.cancel()
        val (stillBelow, shown, _) = framesInASecond()
        assertEquals(0, stillBelow)
        assertTrue("$shown frames", shown in 28..31)

        page.cancel()
        setUp.cancel()
        assertTrue(framesInASecond().first() in 28..31)
        animation.cancel()
    }

    /** Displays with about 60, 90 and 120 frames a second. */
    @Test
    fun scrollingTextTakesEveryFrameOfASlowDisplayAndEverySecondOfAFastOne() {
        assertEquals(listOf(16L, 22L, 16L), listOf(16L, 11L, 8L).map(::textPace))
    }

    @Test
    fun aDecorationIsDrawnWithScrollingTextAndGoesOnWithoutIt() {
        val text = mutableListOf<Long>()
        val window = CoroutineScope(MainQueue() + Display(11L))
        val scrolling = window.launch {
            var last = withFrameNanos { it }
            while (true) last = awaitTextFrame(last) { now -> text += now }
        }
        val decoration = window.launch { while (true) awaitDecorStep(FRAME_STEP_MS) { now -> drawn += now } }
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 30))
        assertTrue("${drawn.size} frames", drawn.size in 25..31)
        assertTrue("no frame of its own", text.containsAll(drawn))

        scrolling.cancel()
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS))
        drawn.clear()
        looper.idleFor(Duration.ofMillis(FRAME_STEP_MS * 30))
        decoration.cancel()
        assertTrue("${drawn.size} frames", drawn.size in 28..31)
    }

    @Test
    fun aViewThatIsADecorationIsDrawnWithScrollingTextAndGoesOnWithoutIt() {
        val text = mutableListOf<Long>()
        val scrolling = CoroutineScope(MainQueue() + Display(11L)).launch {
            var last = withFrameNanos { it }
            while (true) last = awaitTextFrame(last) { text += SystemClock.uptimeMillis() }
        }
        lateinit var frame: DecorFrame
        frame = DecorFrame { drawn += SystemClock.uptimeMillis(); frame.ask(FRAME_STEP_MS) }
        passFrames(100)
        frame.ask(0)
        passFrames(FRAME_STEP_MS * 30)
        assertTrue("${drawn.size} frames", drawn.size in 18..31)
        assertTrue("no frame of its own", text.containsAll(drawn))

        scrolling.cancel()
        passFrames(FRAME_STEP_MS * 2)
        drawn.clear()
        passFrames(FRAME_STEP_MS * 30)
        assertTrue("${drawn.size} frames", drawn.size in 20..31)
        frame.cancel()
        drawn.clear()
        passFrames(FRAME_STEP_MS * 5)
        assertEquals(emptyList<Long>(), drawn)
    }

    @Test
    fun aViewThatIsADecorationGoesOnWhenTheWindowOfTheTextIsHidden() {
        val display = Display(11L)
        val scrolling = CoroutineScope(MainQueue() + display).launch {
            var last = withFrameNanos { it }
            while (true) last = awaitTextFrame(last) {}
        }
        lateinit var frame: DecorFrame
        frame = DecorFrame { drawn += SystemClock.uptimeMillis(); frame.ask(FRAME_STEP_MS) }
        passFrames(100)
        frame.ask(0)
        display.on = false
        passFrames(FRAME_STEP_MS * 30)
        frame.cancel()
        scrolling.cancel()
        assertTrue("${drawn.size} frames", drawn.size in 17..28)
    }

    /** Lets [ms] pass a frame at a time: the frames that a view asks for do not keep the test's clock from jumping. */
    private fun passFrames(ms: Long) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(VIEW_FRAME_MS))
        repeat((ms / VIEW_FRAME_MS).toInt()) { looper.idleFor(Duration.ofMillis(VIEW_FRAME_MS)) }
    }

    /** The time between two moves of scrolling text on a display that draws every [frameMs]. */
    private fun textPace(frameMs: Long): Long {
        drawn.clear()
        val scrolling = CoroutineScope(MainQueue() + Display(frameMs)).launch {
            var last = withFrameNanos { it }
            while (true) last = awaitTextFrame(last) { now -> drawn += now / 1_000_000L }
        }
        looper.idleFor(Duration.ofMillis(frameMs * 40))
        scrolling.cancel()
        return drawn.zipWithNext { one, next -> next - one }.distinct().single()
    }

    @Test
    fun aRoundOfThePageClockStartsOverAndASwayComesBack() {
        val clock = mutableLongStateOf(0L)
        fun at(ms: Long) = clock.apply { longValue = ms }
        assertEquals(listOf(0f, 0.5f, 0f, 0.25f), listOf(0L, 500L, 1_000L, 1_250L).map { at(it).turn(1_000) })
        assertEquals(listOf(0f, 0.5f, 1f, 0.5f, 0f), listOf(0L, 500L, 1_000L, 1_500L, 2_000L).map { at(it).sway(1_000, LinearEasing) })
        assertEquals("eased alike both ways", at(300).sway(1_000), at(1_700).sway(1_000), 1e-6f)
    }

    /** Runs everything on the main thread. Compose's own dispatcher is one for all tests, so it is not used. */
    private class MainQueue : CoroutineDispatcher() {
        private val main = Handler(Looper.getMainLooper())

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            main.post(block)
        }
    }

    /** Draws a frame every [frameMs] milliseconds while somebody waits for one and the display is [on]. */
    private class Display(private val frameMs: Long = 16L) : MonotonicFrameClock {
        private val main = Handler(Looper.getMainLooper())
        var on = true

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { waiting ->
            val now = SystemClock.uptimeMillis()
            val draw = Runnable { waiting.resumeWith(runCatching { onFrame(SystemClock.uptimeMillis() * 1_000_000L) }) }
            if (on) main.postDelayed(draw, frameMs - now % frameMs)
            waiting.invokeOnCancellation { main.removeCallbacks(draw) }
        }
    }
}

/** The time between two frames of the display that views draw on, in milliseconds. */
private const val VIEW_FRAME_MS = 11L
