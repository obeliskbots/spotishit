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

package com.music.spotui.vibes

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How the app is shown: scaled by [scale] and moved by [x] and [y] pixels, with only the rounded
 * box [clip] visible. [corner] is the box's corner radius.
 */
internal data class StageFrame(val scale: Float, val x: Float, val y: Float, val clip: Rect, val corner: Float) {
    /** The place of a box of the app's window, such as a part's, on the screen. */
    fun place(box: Rect): Rect = Rect(x + box.left * scale, y + box.top * scale, x + box.right * scale, y + box.bottom * scale)

    /** The place in the app's window of a point on the screen. */
    fun app(point: Offset): Offset = Offset((point.x - x) / scale, (point.y - y) / scale)

    companion object {
        /** The app filling its window, as outside the editor. */
        fun full(width: Float, height: Float) = StageFrame(1f, 0f, 0f, Rect(0f, 0f, width, height), 0f)

        /** The whole app fitted into [area]. */
        fun whole(area: Rect, width: Float, height: Float, corner: Float): StageFrame {
            if (width <= 0f || height <= 0f) return full(width, height)
            val scale = min(area.width / width, area.height / height)
            val w = width * scale
            val h = height * scale
            val left = area.center.x - w / 2
            val top = area.center.y - h / 2
            return StageFrame(scale, left, top, Rect(left, top, left + w, top + h), corner)
        }

        /**
         * The app enlarged around [part], so that part fills [area] as far as it can without being
         * shown larger than in the app itself. The app always covers the whole visible box.
         */
        fun close(area: Rect, part: Rect, width: Float, height: Float, corner: Float, margin: Float): StageFrame {
            val whole = whole(area, width, height, corner)
            if (width <= 0f || height <= 0f || part.isEmpty) return whole
            val scale = min(area.width / width, area.height / (part.height + margin * 2)).coerceIn(whole.scale, 1f)
            val w = min(area.width, width * scale)
            val h = min(area.height, height * scale)
            val left = area.center.x - w / 2
            val top = area.center.y - h / 2
            val x = (area.center.x - part.center.x * scale).coerceIn(min(left, left + w - width * scale), left)
            val y = (area.center.y - part.center.y * scale).coerceIn(min(top, top + h - height * scale), top)
            return StageFrame(scale, x, y, Rect(left, top, left + w, top + h), corner)
        }

        fun between(a: StageFrame, b: StageFrame, t: Float): StageFrame {
            fun mix(p: Float, q: Float) = p + (q - p) * t
            return StageFrame(
                mix(a.scale, b.scale), mix(a.x, b.x), mix(a.y, b.y),
                Rect(mix(a.clip.left, b.clip.left), mix(a.clip.top, b.clip.top), mix(a.clip.right, b.clip.right), mix(a.clip.bottom, b.clip.bottom)),
                mix(a.corner, b.corner),
            )
        }
    }
}

/**
 * Holds the app's content and, while the Customize editor is open, shows it smaller inside a
 * rounded box. The app keeps the size of its window and is only drawn at another scale, so it
 * looks and lays out exactly as it does outside the editor.
 *
 * Touches on it while editing choose parts: a drag still scrolls the screen, and a tap is given
 * to [onTap] instead of the app.
 */
internal class CustomizeStage(context: Context) : FrameLayout(context) {
    /** Where the app is shown now, or null while it fills the window. */
    var frame by mutableStateOf<StageFrame?>(null)
        private set

    /** Receives a tap at a point of the app's window. Returns true to give the tap to the app as well. */
    var onTap: ((Offset) -> Boolean)? = null

    /** Whether a touch that starts at a point of the app's window may scroll, by direction. */
    var allowsDrag: (Offset, Boolean) -> Boolean = { _, _ -> true }

    /** True while the editor is open; touches are then handled here. */
    var editing = false
        set(value) {
            field = value
            // A screen reader reads the editor, not the picture of the app above it.
            importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            descendantFocusability = if (value) FOCUS_BLOCK_DESCENDANTS else FOCUS_BEFORE_DESCENDANTS
            requestApplyInsets()
        }

    private var target: StageFrame? = null
    private var animator: ValueAnimator? = null

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val f = frame ?: return outline.setRect(0, 0, view.width, view.height)
                outline.setRoundRect(f.clip.left.toInt(), f.clip.top.toInt(), f.clip.right.toInt(), f.clip.bottom.toInt(), f.corner)
            }
        }
        // The editor's own text fields open the keyboard; the app above must not move for it.
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            if (!editing) insets
            else WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.NONE)
                .setVisible(WindowInsetsCompat.Type.ime(), false)
                .build()
        }
    }

    /** Shows the app at [next], moving there over [durationMs] milliseconds, then runs [onEnd]. */
    fun show(next: StageFrame?, durationMs: Long, onEnd: () -> Unit = {}) {
        val width = width.toFloat()
        val height = height.toFloat()
        val end = next ?: StageFrame.full(width, height)
        if (end == target && animator?.isRunning == true) return
        val start = frame ?: StageFrame.full(width, height)
        target = end
        animator?.cancel()
        if (durationMs <= 0L || width <= 0f || start == end || !ValueAnimator.areAnimatorsEnabled()) {
            apply(next)
            onEnd()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = EASE
            addUpdateListener { apply(StageFrame.between(start, end, it.animatedValue as Float)) }
            var cancelled = false
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled) return
                    apply(next)
                    onEnd()
                }
            })
            start()
        }
    }

    private fun apply(next: StageFrame?) {
        frame = next
        CustomizeMode.scale = next?.scale ?: 1f
        val app = getChildAt(0) ?: return
        app.pivotX = 0f
        app.pivotY = 0f
        app.scaleX = next?.scale ?: 1f
        app.scaleY = next?.scale ?: 1f
        app.translationX = next?.x ?: 0f
        app.translationY = next?.y ?: 0f
        clipToOutline = next != null
        invalidateOutline()
    }

    // ---- Touch -------------------------------------------------------------------------------

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tapping = false
    private var forwarding = false
    private val stopHold = Runnable {
        // The app's long-press menus are not part of editing, so a finger that rests ends there.
        if (tapping && forwarding) release()
    }

    private fun release() {
        if (!forwarding) return
        forwarding = false
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!editing) return super.dispatchTouchEvent(event)
        val f = frame ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!f.clip.contains(Offset(event.x, event.y))) return false
                downX = event.x
                downY = event.y
                tapping = true
                forwarding = true
                super.dispatchTouchEvent(event)
                removeCallbacks(stopHold)
                postDelayed(stopHold, HOLD_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tapping = false
                release()
            }
            MotionEvent.ACTION_MOVE -> {
                if (tapping && max(abs(event.x - downX), abs(event.y - downY)) > slop * min(1f, f.scale * 1.4f)) {
                    tapping = false
                    removeCallbacks(stopHold)
                    val across = abs(event.x - downX) > abs(event.y - downY)
                    if (!allowsDrag(f.app(Offset(downX, downY)), across)) release()
                }
                if (forwarding) super.dispatchTouchEvent(event)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(stopHold)
                if (tapping) {
                    val keep = onTap?.invoke(f.app(Offset(event.x, event.y))) == true
                    if (keep && forwarding) super.dispatchTouchEvent(event) else release()
                } else if (forwarding) {
                    super.dispatchTouchEvent(event)
                }
                forwarding = false
                tapping = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(stopHold)
                release()
                tapping = false
            }
        }
        return true
    }

    private companion object {
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        const val HOLD_MS = 260L
    }
}
