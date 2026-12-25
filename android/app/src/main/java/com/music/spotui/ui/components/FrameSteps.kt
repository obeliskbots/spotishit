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
import android.view.View
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.core.os.HandlerCompat
import com.music.spotui.lyrics.SpicyPerformance
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.WeakHashMap
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * The step, in milliseconds, of the one clock that the app's continuous animations follow: the
 * decorations, turning buttons and covers, the playing bars, the backdrop of Now Playing. Animations
 * that wait for the same steps draw together in one display frame. With clocks of their own, each
 * would add its frames to those of the others, although none of them moves any faster.
 */
const val FRAME_STEP_MS = 33L

/**
 * Waits for the next step of the shared clock, then for the display frame, and runs [onFrame] with
 * that frame's time. [periodMs] is rounded down to a whole number of steps, with a minimum of one.
 */
suspend fun <R> awaitFrameStep(periodMs: Long = FRAME_STEP_MS, onFrame: (Long) -> R): R {
    restUntilStep(periodMs)
    return TextFrames.ofWindow().nextFrame(onFrame)
}

/**
 * Like [awaitFrameStep], for a decoration that sways or twinkles: while text moves in the same window,
 * the decoration is drawn in the next frame of that text and not in one of its own. Every display
 * frame costs about the same energy, whether one or several things change in it. The steps are less
 * even then, which would show on a turning record.
 */
suspend fun awaitDecorStep(periodMs: Long = FRAME_STEP_MS, onFrame: (Long) -> Unit) {
    restUntilStep(periodMs)
    drawWithOthers(onFrame)
}

/** Waits for the step of the shared clock closest to [millis] from now, for a change that is drawn as with [awaitDecorStep]. */
suspend fun awaitStepAfter(millis: Long) {
    val now = SystemClock.uptimeMillis()
    val step = (now + max(FRAME_STEP_MS, millis) + FRAME_STEP_MS / 2) / FRAME_STEP_MS * FRAME_STEP_MS
    rest(step - now)
    drawWithOthers {}
}

private suspend fun drawWithOthers(onFrame: (Long) -> Unit) {
    VideoPictures.awaitNext()
    BackdropSteps.awaitNext()
    val window = TextFrames.ofWindow()
    if (!window.join(onFrame)) window.nextFrame(onFrame)
}

private suspend fun restUntilStep(periodMs: Long) {
    val period = max(FRAME_STEP_MS, periodMs / FRAME_STEP_MS * FRAME_STEP_MS)
    rest(period - SystemClock.uptimeMillis() % period)
}

/**
 * The time after a frame, in milliseconds, before scrolling text asks for its next one: longer than a
 * frame of a display with 90 or 120 frames a second and shorter than one of a display with 60.
 */
const val TEXT_REST_MS = 12L

/**
 * Waits for the display frame in which moving text, such as a scrolling title or sung words, moves on
 * after the one at [last], and runs [onFrame] with its time: every frame of a display with 60 frames
 * a second, every second one of a faster display. On the steps of the shared clock a title moves
 * about three pixels at a time, which the eye notices while it reads. At this pace it is one or two,
 * as with every frame.
 */
suspend fun awaitTextFrame(last: Long, onFrame: (Long) -> Unit): Long = TextFrames.ofWindow().ask {
    val wait = last / NANOS_PER_MS + TEXT_REST_MS - SystemClock.uptimeMillis()
    if (wait > 0L) rest(wait)
    nextFrame { now ->
        onFrame(now)
        drawGuests(now)
        now
    }
}

/**
 * One frame of a decoration that is drawn by a view, such as the colours behind the lyrics: what
 * [awaitDecorStep] is for Compose. [draw] runs once for every [ask], in a frame that moving text
 * draws anyway or for the next one of the display. For the main thread.
 */
class DecorFrame(private val draw: Runnable) {
    private val guest = object : TextFrames.Guest {
        override fun draw(now: Long) {
            main.removeCallbacks(late)
            draw.run()
        }

        override fun leave() {
            main.removeCallbacks(late)
            draw.run()
        }
    }

    /** Runs when the text has not moved on, because its window was hidden right after its last frame. */
    private val late: Runnable = Runnable {
        TextFrames.forget(guest)
        guest.leave()
    }
    private val due = Runnable {
        val text = TextFrames.moving()
        if (text == null) {
            guest.leave()
        } else {
            text.add(guest)
            main.postDelayed(late, STILL_MOVING_MS)
        }
    }

    /** Asks for a frame in [delayMs]. */
    fun ask(delayMs: Long) {
        main.postDelayed(due, delayMs)
    }

    /** Takes back what was asked for. */
    fun cancel() {
        main.removeCallbacks(due)
        main.removeCallbacks(late)
        TextFrames.forget(guest)
    }
}

/**
 * The frames of moving text that is drawn by a view, such as sung words: what [awaitTextFrame] is for
 * Compose. The view is part of a Compose page, whose decorations are then drawn in the same frames. For
 * the main thread.
 */
class TextFrameLoop(private val view: View, private val text: Text) {
    fun interface Text {
        /** Draws the frame at [now], in nanoseconds, and returns whether the text moves on in the next one. */
        fun draw(now: Long): Boolean
    }

    private var frames: Job? = null

    /** Draws frames until [stop]: at the pace of moving text, or one for each step of the shared clock while it rests. */
    fun start() {
        if (frames != null) return
        val page = view.findViewTreeCompositionContext() ?: return
        frames = CoroutineScope(page.effectCoroutineContext).launch {
            var last = 0L
            var moving = true
            val onFrame: (Long) -> Unit = { now ->
                last = now
                moving = text.draw(now)
            }
            while (isActive) if (moving) awaitTextFrame(last, onFrame) else awaitFrameStep(onFrame = onFrame)
        }
    }

    fun stop() {
        frames?.cancel()
        frames = null
    }
}

/** The frames that the animations of one window ask for, and what is drawn with the next one of its moving text. Main thread. */
private class TextFrames {
    interface Guest {
        /** Called in the frame at [now], in nanoseconds. */
        fun draw(now: Long)

        /** Called instead when the text came to rest: the guest takes a frame of its own. */
        fun leave()
    }

    private var asked = 0
    private val guests = ArrayList<Guest>()

    /** When Compose's own clock last gave this window a frame, in uptime milliseconds. */
    private var seenAtMs = 0L

    /** Windows are numbered in the order in which they open, so a higher one lies over a lower one. */
    private val number = ++opened

    /** How many pages with a window of their own lie over this window and hide it. */
    private val covers = MutableStateFlow(0)

    /**
     * Runs [onFrame] with the time of the next display frame and returns once its changes are to be
     * drawn. Changes made within a frame, as with [withFrameNanos], make Android ask the display for
     * one more, in which nothing is left to do: half of the frames that woke the main thread were
     * such ones. Made shortly before the frame, they are drawn in it and ask for no other.
     *
     * Compose's clock stands still while the window is hidden, so one frame in [SEEN_FOR_MS] still
     * comes from it. An animation of a hidden window then waits there. One that is covered by another
     * window of the app is not hidden for the system, so its animations wait here.
     */
    suspend fun <R> nextFrame(onFrame: (Long) -> R): R {
        if (covers.value > 0) covers.first { it == 0 }
        val compose = currentCoroutineContext()[ContinuationInterceptor] is AndroidUiDispatcher
        if (!compose || SystemClock.uptimeMillis() - seenAtMs >= SEEN_FOR_MS) {
            return withFrameNanos { now ->
                seenAtMs = SystemClock.uptimeMillis()
                DisplayFrames.seen(now)
                onFrame(now)
            }
        }
        return onFrame(DisplayFrames.next()).also { Snapshot.sendApplyNotifications() }
    }

    /** Runs [frame], which waits for one frame of the text. */
    suspend fun <R> ask(frame: suspend TextFrames.() -> R): R {
        asked++
        try {
            return frame()
        } finally {
            if (--asked == 0) release(Guest::leave)
        }
    }

    /** Runs [onFrame] in the next frame of the text and returns true, or returns false when no text moves. */
    suspend fun join(onFrame: (Long) -> Unit): Boolean = asked > 0 && suspendCancellableCoroutine { drawn ->
        val guest = object : Guest {
            override fun draw(now: Long) {
                onFrame(now)
                drawn.resume(true)
            }

            override fun leave() = drawn.resume(false)
        }
        guests += guest
        drawn.invokeOnCancellation { guests -= guest }
    }

    fun add(guest: Guest) {
        guests += guest
    }

    fun drawGuests(now: Long) {
        latest = this
        latestAtMs = SystemClock.uptimeMillis()
        release { it.draw(now) }
    }

    private inline fun release(each: (Guest) -> Unit) {
        val leaving = guests.toList()
        guests.clear()
        leaving.forEach(each)
    }

    companion object {
        private val windows = WeakHashMap<MonotonicFrameClock, TextFrames>()

        /** The text that was drawn last, of all windows, and when that was, in milliseconds. */
        private var latest: TextFrames? = null
        private var latestAtMs = 0L

        /** Those of the window the caller draws in: each has a clock of its own, which stops while it is hidden. */
        suspend fun ofWindow(): TextFrames =
            windows.getOrPut(checkNotNull(currentCoroutineContext()[MonotonicFrameClock])) { TextFrames() }

        /** Those of a window in which text moves right now; text in a hidden window waits for a frame that does not come. */
        fun moving(): TextFrames? =
            latest?.takeIf { it.asked > 0 && SystemClock.uptimeMillis() - latestAtMs < STILL_MOVING_MS }

        /** Tells [onChange] whether a page lies over the caller's window, now and whenever that changes. */
        suspend fun watchCovers(onChange: (Boolean) -> Unit) =
            ofWindow().covers.map { it > 0 }.distinctUntilChanged().collect { onChange(it) }

        fun forget(guest: Guest) = windows.values.forEach { it.guests -= guest }

        /** How many windows have opened. */
        private var opened = 0

        /** Those of a window that opens with [context], which gives it its number before anything moves there. */
        fun open(context: CoroutineContext) {
            context[MonotonicFrameClock]?.let { windows[it] = TextFrames() }
        }

        /** Rests the animations of the windows below the caller's until the caller is cancelled. */
        suspend fun coverBelow() {
            val own = ofWindow()
            val below = windows.values.filter { it.number < own.number }
            below.forEach { it.covers.value++ }
            try {
                awaitCancellation()
            } finally {
                below.forEach { it.covers.value-- }
            }
        }
    }
}

/** Knows the window whose Compose content runs with [context]; called when it opens. */
internal fun windowOpened(context: CoroutineContext) = TextFrames.open(context)

/**
 * For a page that fills the screen with a window of its own: what moves by itself in the windows below
 * rests while the page is open, because nobody can see it. The system does not tell a window that another
 * one hides it, so lights and playing bars would be drawn there all the time.
 */
@Composable
internal fun CoversWindowsBelow() {
    LaunchedEffect(Unit) { coverWindowsBelow() }
}

internal suspend fun coverWindowsBelow() {
    // They are still seen while this window comes in.
    rest(COVERED_AFTER_MS)
    TextFrames.coverBelow()
}

/**
 * For what moves without the shared clock, such as a video: tells [onChange] whether a page with a
 * window of its own hides the caller's window. [key] is what [onChange] belongs to.
 */
@Composable
internal fun WhenCovered(key: Any?, onChange: (Boolean) -> Unit) {
    val latest by rememberUpdatedState(onChange)
    LaunchedEffect(key) { watchCovered { latest(it) } }
}

internal suspend fun watchCovered(onChange: (Boolean) -> Unit) = TextFrames.watchCovers(onChange)

/**
 * The time, in milliseconds, that the endless animations of a page follow: a drifting picture, a
 * pulsing dot, a turning logo. It counts on the steps of the shared clock, because an infinite
 * transition draws in every frame of the display, up to 120 times a second for as long as the page
 * is open. It stands still while the app is hidden or the display is off, and is null where nothing
 * should move. Read it only while drawing; [turn] and [sway] make a position of it.
 */
@Composable
fun rememberStepClock(active: Boolean = true): LongState? {
    val elapsed = remember { mutableLongStateOf(0L) }
    if (!active || !rememberAnimationsActive()) return null
    LaunchedEffect(elapsed) {
        while (true) {
            // A dialog has a lifecycle of its own, which goes on while the app is hidden.
            if (!SpicyPerformance.analyze()) awaitVisible()
            val start = awaitFrameStep { it } - elapsed.longValue * NANOS_PER_MS
            while (SpicyPerformance.analyze()) awaitFrameStep { now -> elapsed.longValue = (now - start) / NANOS_PER_MS }
        }
    }
    return elapsed
}

/** How far this clock is through a round of [periodMs], from 0 to 1. Every round starts over at 0. */
fun LongState.turn(periodMs: Int): Float = longValue % periodMs / periodMs.toFloat()

/** A movement from 0 to 1 and back, each way in [periodMs]. */
fun LongState.sway(periodMs: Int, easing: Easing = FastOutSlowInEasing): Float {
    val way = longValue % (2L * periodMs) / periodMs.toFloat()
    return easing.transform(if (way <= 1f) way else 2f - way)
}

private const val NANOS_PER_MS = 1_000_000L

/** How long, in milliseconds, the animations of a window go on before they ask again whether it is shown. */
private const val SEEN_FOR_MS = 1_000L

/** Longer than the longest animation with which a window opens, in milliseconds. */
private const val COVERED_AFTER_MS = 600L

/** Moving text whose last frame is longer ago than this, in milliseconds, counts as resting. */
private const val STILL_MOVING_MS = 100L

/** Posts to the main thread past the barrier that a pending layout sets, as Compose's own dispatcher does. */
private val main by lazy { HandlerCompat.createAsync(Looper.getMainLooper()) }

/**
 * Waits [ms] on the main thread. The dispatcher of Compose has no timer, so `delay` would wake a
 * second thread for every step, only for that thread to wake this one. A dispatcher with a timer of
 * its own, such as the one of a test, keeps it.
 */
@OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)
internal suspend fun rest(ms: Long) {
    val dispatcher = currentCoroutineContext()[ContinuationInterceptor] as? CoroutineDispatcher
    if (dispatcher == null || dispatcher is Delay) return delay(ms)
    suspendCancellableCoroutine { waiting ->
        val wake = Runnable { with(waiting) { dispatcher.resumeUndispatched(Unit) } }
        main.postDelayed(wake, ms)
        waiting.invokeOnCancellation { main.removeCallbacks(wake) }
    }
}

/**
 * Places the frames of one animation on the steps of the shared clock for a period that need not be a
 * whole number of steps. Its frames then come at uneven distances, but as often as asked for.
 */
class FramePace {
    private var due = 0L

    /** Starts over, for an animation that rested. */
    fun restart() {
        due = 0L
    }

    /**
     * The milliseconds from [now], in uptime, until the step the next frame belongs to: the one
     * closest to [periodMs] after the last frame was due.
     */
    fun untilNext(now: Long, periodMs: Long): Long {
        due = if (due == 0L) now + periodMs else max(due + periodMs, now)
        val step = (due / FRAME_STEP_MS.toDouble()).roundToLong() * FRAME_STEP_MS
        val soonest = now - now % FRAME_STEP_MS + FRAME_STEP_MS
        return max(step, soonest) - now
    }
}
