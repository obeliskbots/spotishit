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

import android.os.SystemClock
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker1D
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a pulled page uncovers. */
internal interface PageBelow {
    /** Drawn below the pulled page, or null when something is drawn there already. */
    val picture: ImageBitmap? get() = null

    /** Whether something is seen below the pulled page now. It then slides away before it is left. */
    val seen: Boolean

    /** The page may move in a moment, because a finger is on it or it is about to leave. */
    fun touched() {}

    /** Returns once what [touched] prepares can be seen. */
    suspend fun ready() {}

    /** The page is in its place without a finger on it, or has left. */
    fun rest() {}

    /** The page has slid away, and what was below it is shown by itself again. */
    fun uncovered() {}

    /** Nothing but the background, until the page is left. */
    object Empty : PageBelow {
        override val seen = false
    }

    /** A page that is there all the time. */
    object Present : PageBelow {
        override val seen = true
    }
}

/**
 * Moves Now Playing. It rises over the page it is opened from, follows a finger that drags down
 * from the top of the page, wherever on the page it starts (the cover, a Canvas, a video or the
 * controls), and closes when it is let go far enough or fast enough. A drag that first scrolls the
 * page, or a list on it, only scrolls.
 *
 * The page starts [from] pixels below its place.
 */
internal class PlayerPull(private val scope: CoroutineScope, from: Int = 0) {
    /** How far the page is below its place, in pixels. */
    var offset by mutableFloatStateOf(from.toFloat())
        private set

    var below: PageBelow = PageBelow.Empty
    var enabled = true
    var minVelocity = 0f
    var height = 0
        private set

    /** Leaves the page; returns false when there is no page to go back to. */
    var close: () -> Boolean = { false }

    /** Whether the page is on its way out. */
    var closing by mutableStateOf(false)
        private set

    /** Follows the way of the page under the finger, for [fingerSpeed]. */
    private val way = VelocityTracker1D(isDataDifferential = false)
    private var scrolled = false
    private var rising = from > 0
    private var settling: Job? = null

    init {
        leaving = false
        pulled = rising
    }

    /** Moves a page that starts below its place there. */
    fun rise() {
        if (rising) moveBack(RISE_MS, LinearOutSlowInEasing)
    }

    /** The page has been laid out in [size]. */
    fun sized(size: IntSize) {
        height = size.height
        val picture = below.picture ?: return
        // The page below was drawn for another size, so a rising page is in its place at once.
        if (rising && (picture.width != size.width || picture.height != size.height)) {
            settling?.cancel()
            offset = 0f
            arrived()
        }
    }

    /** Closes the page as the arrow on it and Back do. It slides away when the page below can be seen. */
    fun leave() {
        if (closing) return
        below.touched()
        if (!below.seen) {
            close()
            return
        }
        closing = true
        pulled = true
        settling?.cancel()
        settling = scope.launch {
            below.ready()
            slideAway()
        }
    }

    /** A finger touches the page. A page that is moving back up is taken where it is. */
    fun touched() {
        scrolled = false
        if (closing) return
        settling?.cancel()
        way.resetTracking()
        below.touched()
    }

    /** The finger left the page. It may have stopped the page on its way back without dragging it. */
    fun released() {
        if (closing || settling?.isActive == true) return
        if (offset > 0f) moveBack() else below.rest()
    }

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (closing) return available
            if (offset <= 0f || available.y >= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
            return Offset(0f, moveBy(available.y))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) scrolled = true
            if (!enabled || closing || scrolled || available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
            return Offset(0f, moveBy(available.y))
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (offset <= 0f) return Velocity.Zero
            settle(fingerSpeed(available.y))
            return available
        }
    }

    private fun moveBy(delta: Float): Float {
        val before = offset
        offset = (before + delta).coerceAtLeast(0f)
        way.addDataPoint(SystemClock.uptimeMillis(), offset)
        if (before == 0f && offset > 0f) {
            pulled = true
        } else if (before > 0f && offset == 0f) {
            pulled = false
        }
        // The part of the finger's way that is less than the page can move belongs to the list.
        return offset - before
    }

    /**
     * The speed of the finger that let the page go. Compose [reported] adds how fast the list moves
     * on the screen to it, which is twice the speed for a page that follows the finger. The page's
     * own way is too short to tell the speed when the finger moved it only once or twice.
     */
    private fun fingerSpeed(reported: Float): Float {
        val speed = way.calculateVelocity()
        return if (speed != 0f && abs(speed) < abs(reported)) speed else reported
    }

    private fun settle(velocity: Float) {
        if (closing) return
        if (closes(offset, velocity, height, minVelocity)) {
            closing = true
            settling?.cancel()
            if (below.seen) {
                settling = scope.launch {
                    below.ready()
                    slideAway()
                }
                return
            }
            leaving = true
            if (close()) return
            closing = false
            leaving = false
        }
        moveBack()
    }

    /** The page leaves once it is out of sight, so the work of showing the next one disturbs no movement. */
    private suspend fun slideAway() {
        animate(offset, height.toFloat(), animationSpec = tween(SETTLE_MS, easing = LinearOutSlowInEasing)) { value, _ -> offset = value }
        below.uncovered()
        if (close()) return
        closing = false
        moveBack()
    }

    private fun moveBack(duration: Int = SETTLE_MS, easing: Easing = FastOutSlowInEasing) {
        settling?.cancel()
        settling = scope.launch {
            animate(offset, 0f, animationSpec = tween(duration, easing = easing)) { value, _ -> offset = value }
            arrived()
        }
    }

    private fun arrived() {
        rising = false
        pulled = false
        below.rest()
    }

    companion object {
        private const val SETTLE_MS = 220
        private const val RISE_MS = 300

        /** The part of the page's height after which letting go closes it without speed. */
        private const val CLOSE_AT = 0.2f

        /** True from the moment a pulled page slides away until the next one opens. */
        private var leaving = false

        /** Whether Now Playing is away from its place, so that what lies below it can be seen. */
        var pulled by mutableStateOf(false)
            private set

        /** The movement of Now Playing while it is a page of the navigation graph, and not a pane. */
        var page by mutableStateOf<PlayerPull?>(null)
            internal set

        /** How Now Playing leaves: after a pull it goes on down, otherwise it is gone at once. */
        fun exit(): ExitTransition =
            if (leaving) slideOutVertically(tween(SETTLE_MS, easing = FastOutSlowInEasing)) { it } else ExitTransition.None

        /** Whether a page of [height] pulled down by [offset] closes when it is let go with [velocity] (down is positive). */
        internal fun closes(offset: Float, velocity: Float, height: Int, minVelocity: Float): Boolean = when {
            velocity > minVelocity -> true
            velocity < -minVelocity -> false
            else -> height > 0 && offset > height * CLOSE_AT
        }
    }
}

/**
 * A [PlayerPull] that uncovers [below], leaves the page with [close] and moves it only while [enabled]. A new
 * [opening] of a page that is still sliding away starts at its place again.
 */
@Composable
internal fun rememberPlayerPull(
    enabled: Boolean,
    opening: Int = 0,
    below: PageBelow = PageBelow.Empty,
    close: () -> Boolean,
): PlayerPull {
    val scope = rememberCoroutineScope()
    // Only when Now Playing opens is the page below it seen before anything touches Now Playing.
    val pull = remember(opening) { PlayerPull(scope, from = below.picture?.height ?: 0) }
    val minVelocity = with(LocalDensity.current) { 125.dp.toPx() }
    DisposableEffect(below) { onDispose { below.rest() } }
    DisposableEffect(pull, below) {
        if (below !== PageBelow.Present) PlayerPull.page = pull
        onDispose { if (PlayerPull.page === pull) PlayerPull.page = null }
    }
    LaunchedEffect(pull) { pull.rise() }
    SideEffect {
        pull.below = below
        pull.enabled = enabled
        pull.close = close
        pull.minVelocity = minVelocity
    }
    return pull
}

/** The page moved by [pull]; its upper corners are round while it is away from its place. */
internal fun Modifier.pulledBy(pull: PlayerPull): Modifier = this
    .onSizeChanged(pull::sized)
    .drawBehind {
        val picture = pull.below.picture ?: return@drawBehind
        if (picture.height != size.height.roundToInt()) return@drawBehind
        // Tabs beside the page make it narrower. They are at the start, so it keeps to the end.
        val room = if (layoutDirection == LayoutDirection.Ltr) size.width - picture.width else 0f
        drawImage(picture, Offset(room, 0f))
    }
    .graphicsLayer {
        if (pull.offset > 0f) {
            translationY = pull.offset
            shape = PulledPage
            clip = true
        }
    }

/** Bars at the lower end of the window, drawn only where Now Playing as a page does not cover them. */
internal fun Modifier.beneathPlayer(): Modifier = drawWithContent {
    val pull = PlayerPull.page
    val top = if (pull == null) size.height else pull.offset - (pull.height - size.height)
    if (top >= size.height) {
        drawContent()
    } else if (pull != null && pull.offset > 0f) {
        val whole = Size(size.width, pull.height.toFloat())
        val page = Path().apply { addOutline(PulledPage.createOutline(whole, layoutDirection, this@drawWithContent)) }
        page.translate(Offset(0f, top))
        clipPath(page, ClipOp.Difference) { this@drawWithContent.drawContent() }
    }
}

/**
 * A page with round upper corners. The lower ones are round as well, but lie below the page and the
 * screen: a shape with four equal corners is clipped by the page's own render node. With any other
 * shape Android 12 and older record the page again first, and it is not seen until they have.
 */
private object PulledPage : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = with(density) { 24.dp.toPx() }
        return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height + corner, CornerRadius(corner)))
    }
}

/** The scrolling content of the page, whose unused downward drags move it. */
internal fun Modifier.pullsDown(pull: PlayerPull): Modifier = this
    .nestedScroll(pull.connection)
    .pointerInput(pull) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pull.touched()
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
            pull.released()
        }
    }
