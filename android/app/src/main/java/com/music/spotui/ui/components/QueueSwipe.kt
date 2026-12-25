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

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The swipe to the right that adds a song row to the queue.
 *
 * The row takes the gesture only when the finger starts almost straight to the right
 * ([decide]); any steeper start belongs to the list, for the rest of that touch. The row then
 * follows the finger up to [MAX_FRACTION] of its width, and letting go counts from half of that.
 * The speed of the finger plays no part, so a short flick returns the row without an effect.
 */
internal class QueueSwipe {
    /** How far the row is moved to the right, in pixels. Read while drawing only. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** True from the moment the row takes a gesture until it is back in place. */
    var active by mutableStateOf(false)
        private set

    /** The farthest the row moves, in pixels, from the width measured at the start of a gesture. */
    var limit = 0f
        private set

    private var travelled = 0f
    private var motion: Job? = null

    fun start(rowWidth: Int, first: Float) {
        motion?.cancel()
        limit = rowWidth * MAX_FRACTION
        travelled = 0f
        active = true
        move(first)
    }

    /** Moves the row by [amount]; true when this step reached the point from which letting go counts. */
    fun move(amount: Float): Boolean {
        val before = counts()
        travelled += amount
        offset = travelled.coerceIn(0f, limit)
        return !before && counts()
    }

    /** True when letting go now adds the song. */
    fun counts(): Boolean = limit > 0f && offset >= limit * COUNTS_FROM

    /**
     * Ends the gesture. An accepted one runs [onAccepted], moves the row to its limit and back; any
     * other one moves it back.
     */
    fun release(scope: CoroutineScope, completed: Boolean, onAccepted: () -> Unit) {
        val accepted = completed && counts()
        if (accepted) onAccepted()
        motion = scope.launch {
            if (accepted) {
                animate(offset, limit, animationSpec = SETTLE) { value, _ -> offset = value }
                delay(HOLD_MS)
            }
            animate(offset, 0f, animationSpec = SETTLE) { value, _ -> offset = value }
            active = false
        }
    }

    /** What a touch that has moved by some distance means for the row. */
    enum class Start { WAIT, ROW, LIST }

    companion object {
        /** The farthest the row moves, as a part of its width. */
        const val MAX_FRACTION = 0.45f

        /** Letting go counts from this part of the farthest distance. */
        const val COUNTS_FROM = 0.5f

        /** The sideways distance must be at least this many times the distance up or down. */
        const val STRAIGHTNESS = 3f

        private const val HOLD_MS = 90L
        private val SETTLE = spring<Float>(stiffness = 1500f, visibilityThreshold = 0.5f)

        /** Decides whose gesture a touch is once it has moved by [dx] and [dy] pixels. */
        fun decide(dx: Float, dy: Float, slop: Float): Start = when {
            abs(dx) <= slop && abs(dy) <= slop -> Start.WAIT
            dx > slop && dx >= abs(dy) * STRAIGHTNESS -> Start.ROW
            else -> Start.LIST
        }
    }
}

/** Reads touches for [swipe]; [onAccepted] runs when the listener lets go far enough to the right. */
internal suspend fun PointerInputScope.detectQueueSwipe(
    swipe: QueueSwipe,
    scope: CoroutineScope,
    view: View,
    onAccepted: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
        if (!change.pressed || change.isConsumed) return@awaitEachGesture
        val moved = change.position - down.position
        when (QueueSwipe.decide(moved.x, moved.y, slop)) {
            QueueSwipe.Start.WAIT -> continue
            QueueSwipe.Start.LIST -> return@awaitEachGesture
            QueueSwipe.Start.ROW -> {
                change.consume()
                swipe.start(size.width, moved.x - slop)
                break
            }
        }
    }
    val completed = horizontalDrag(down.id) { change ->
        if (swipe.move(change.positionChange().x)) tick(view)
        change.consume()
    }
    swipe.release(scope, completed, onAccepted)
}

/** One short vibration at the point from which letting go adds the song. */
private fun tick(view: View) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        view.haptic(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
    } else {
        Haptics.buzz(view.context)
    }
}
