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

package com.music.spotui.stream

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.music.spotui.automix.TransitionFrame
import com.music.spotui.automix.TransitionStyle
import com.music.spotui.automix.Transitions
import java.util.Locale
import kotlin.math.ln

/**
 * The transition parts of Settings › Sound › Transitions: a card for each style with a sketch of
 * how its two songs meet, and a card that names the next blend with a button to hear it.
 */
internal object TransitionCards {
    /** Where the incoming song is heard in each style's sketch. */
    private fun sketchEntry(style: TransitionStyle): Float = when (style) {
        TransitionStyle.RISE -> 0.55f
        TransitionStyle.ECHO -> 0.12f
        TransitionStyle.BRAKE -> 0.87f
        TransitionStyle.CUT -> 0.5f
        else -> 0f
    }

    /**
     * Adds the style cards to [parent], two to a row. Choosing one stores it and runs [changed].
     */
    @JvmStatic
    fun styles(c: Context, parent: LinearLayout, changed: Runnable) {
        val grid = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        grid.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 6))
        parent.addView(grid, LinearLayout.LayoutParams(-1, -2))
        fun draw() {
            grid.removeAllViews()
            val current = Transitions.style()
            val all = TransitionStyle.entries
            var row: LinearLayout? = null
            all.forEachIndexed { index, style ->
                if (index % 2 == 0) {
                    row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                    grid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(c, 8) })
                }
                val selected = style == current
                val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                card.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 12))
                val fill = GradientDrawable().apply {
                    setColor(SettingsKit.GROUP)
                    cornerRadius = dp(c, 16).toFloat()
                    setStroke(dp(c, if (selected) 2 else 1), if (selected) SettingsKit.ACCENT else 0xff3a3a3c.toInt())
                }
                card.background = RippleDrawable(ColorStateList.valueOf(0x24ffffff), fill, null)
                card.addView(StyleSketch(c, style, selected), LinearLayout.LayoutParams(-1, dp(c, 50)))
                val title = PlaybackSettingsUi.text(c, style.title, 14, 1, SettingsKit.TEXT)
                card.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 8) })
                val blurb = PlaybackSettingsUi.text(c, style.blurb, 11, 0, SettingsKit.MUTED).apply {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                }
                card.addView(blurb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 2) })
                card.isFocusable = true
                card.isClickable = true
                Lang.describe(card, style.title + ", " + style.blurb + if (selected) ", selected" else "")
                card.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (Transitions.style() != style) {
                        Transitions.setStyle(c, style)
                        SoundFx.changed()
                        draw()
                        changed.run()
                    }
                }
                row?.addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    marginStart = dp(c, 4)
                    marginEnd = dp(c, 4)
                })
            }
            // An odd count leaves the last row with one card; a spacer keeps it at half width.
            if (all.size % 2 == 1) row?.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply {
                marginStart = dp(c, 4)
                marginEnd = dp(c, 4)
            })
        }
        draw()
    }

    /**
     * Adds the card that names the next blend and offers to play it now. The card reads the plan
     * once a second while it is on screen.
     */
    @JvmStatic
    fun next(c: Context, parent: LinearLayout) {
        val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        card.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14))
        card.background = GradientDrawable().apply {
            setColor(SettingsKit.GROUP)
            cornerRadius = dp(c, 16).toFloat()
        }
        val heading = PlaybackSettingsUi.text(c, "Next transition", 12, 1, SettingsKit.MUTED)
        val main = PlaybackSettingsUi.text(c, "", 16, 1, SettingsKit.TEXT)
        val detail = PlaybackSettingsUi.text(c, "", 12, 0, SettingsKit.MUTED)
        val hear = PlaybackSettingsUi.text(c, "Hear it now", 14, 1, 0xff000000.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(c, 18), dp(c, 9), dp(c, 18), dp(c, 9))
            background = RippleDrawable(
                ColorStateList.valueOf(0x33000000),
                GradientDrawable().apply { setColor(SettingsKit.ACCENT); cornerRadius = dp(c, 20).toFloat() },
                null,
            )
            isFocusable = true
            isClickable = true
        }
        card.addView(heading)
        card.addView(main, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 4) })
        card.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 2) })
        card.addView(hear, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 12) })
        hear.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM.takeIf { android.os.Build.VERSION.SDK_INT >= 30 } ?: HapticFeedbackConstants.VIRTUAL_KEY)
            if (!CrossfadeStart.hearNext(c)) {
                com.music.spotui.update.AppNotice.show(Lang.t("Play a song that has another song after it"))
            }
        }
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 6))
        })
        val refresh = object : Runnable {
            override fun run() {
                describe(main, detail, hear)
                if (card.isAttachedToWindow) card.postDelayed(this, 1_000L)
            }
        }
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                card.removeCallbacks(refresh)
                refresh.run()
            }

            override fun onViewDetachedFromWindow(v: View) {
                card.removeCallbacks(refresh)
            }
        })
        describe(main, detail, hear)
    }

    private fun describe(main: TextView, detail: TextView, hear: TextView) {
        val next = Transitions.upcoming
        if (next == null) {
            val style = Transitions.style()
            main.text = if (style == TransitionStyle.SMART) "Smart picks a style for each pair of songs" else style.title
            detail.text = "Planned when a song with another song after it nears its end"
            hear.alpha = 0.9f
            return
        }
        val name = if (next.style == TransitionStyle.SMART) "Smart chose ${next.chosen.title}" else next.chosen.title
        main.text = String.format(Locale.ROOT, "%s · %.1f s", name, next.fadeMs / 1000.0)
        val parts = ArrayList<String>()
        parts += "Starts at " + clock(next.mixOutAtMs)
        if (kotlin.math.abs(next.speed - 1f) > 0.001f) {
            parts += String.format(Locale.ROOT, "next song at %.1f %% speed", next.speed * 100)
        }
        detail.text = parts.joinToString(" · ")
        hear.alpha = 1f
    }

    private fun clock(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, (ms / 1_000) % 60)

    private fun dp(c: Context, value: Int): Int = Math.round(value * c.resources.displayMetrics.density)

    /**
     * A small drawing of one style: the outgoing song's level in grey, the incoming song's in
     * green, filter sweeps as dashed lines, echo repeats as fading bars and a tape stop's speed as
     * a falling dashed line. The curves come from [Transitions.frame], so they show what the blend
     * really does. The selected card's drawing has a moving playhead.
     */
    private class StyleSketch(c: Context, private val style: TransitionStyle, private val selected: Boolean) : View(c) {
        private val density = c.resources.displayMetrics.density
        private val outgoing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xffb0b0b5.toInt()
        }
        private val incoming = Paint(outgoing).apply { color = SettingsKit.ACCENT }
        private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            pathEffect = DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
        }
        private val bars = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66ffffff
            strokeWidth = 1.5f * density
        }
        private val path = Path()
        private val began = SystemClock.uptimeMillis()

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            val pad = 3 * density
            val top = pad
            val bottom = h - pad
            fun y(level: Float) = bottom - (bottom - top) * level.coerceIn(0f, 1f)
            fun x(p: Float) = pad + (w - 2 * pad) * p
            if (style == TransitionStyle.SMART) {
                // Smart: faint sketches of the styles it chooses from, with the fade on top.
                for (option in listOf(TransitionStyle.RISE, TransitionStyle.SWAP, TransitionStyle.ECHO)) {
                    curves(canvas, option, ::x, ::y, 0x40)
                }
                curves(canvas, TransitionStyle.FADE, ::x, ::y, 0xff)
                spark(canvas, w - 10 * density, top + 7 * density, 6 * density)
            } else {
                curves(canvas, style, ::x, ::y, 0xff)
            }
            if (selected) {
                val cycle = 2_600L
                val p = ((SystemClock.uptimeMillis() - began) % cycle) / cycle.toFloat()
                canvas.drawLine(x(p), top, x(p), bottom, head)
                postInvalidateOnAnimation()
            }
        }

        private fun curves(canvas: Canvas, s: TransitionStyle, x: (Float) -> Float, y: (Float) -> Float, alpha: Int) {
            val entry = sketchEntry(s)
            val steps = 64
            val frames = Array(steps + 1) { Transitions.frame(s, it / steps.toFloat(), 0, entry) }
            // Filter sweeps, drawn on a logarithmic scale from 20 Hz (bottom) to 20 kHz (top).
            if (alpha == 0xff) {
                sweep(canvas, frames, x, y, outgoingSide = true)
                sweep(canvas, frames, x, y, outgoingSide = false)
            }
            if (s == TransitionStyle.ECHO && alpha == 0xff) {
                // Echo repeats after the direct sound stops.
                bars.color = 0x99b0b0b5.toInt()
                val stop = frames.indexOfFirst { it.outgoingDry < 0.05f }.coerceAtLeast(0) / steps.toFloat()
                var level = 0.8f
                var p = stop
                val width = 2.4f * density
                while (p < 0.98f && level > 0.08f) {
                    val volume = Transitions.frame(s, p, 0, entry).outgoingVolume
                    val cx = x(p)
                    canvas.drawRect(cx - width / 2, y(level * volume), cx + width / 2, y(0f), bars)
                    level *= 0.6f
                    p += 0.11f
                }
            }
            if (s == TransitionStyle.BRAKE && alpha == 0xff) {
                dashed.color = 0x99b0b0b5.toInt()
                path.reset()
                frames.forEachIndexed { i, f ->
                    val px = x(i / steps.toFloat())
                    val py = y(f.outgoingRate * 0.9f)
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                canvas.drawPath(path, dashed)
            }
            line(canvas, frames, x, y, outgoing, alpha) { it.outgoingVolume * it.outgoingDry }
            line(canvas, frames, x, y, incoming, alpha) { if (it.incomingPlays) it.incomingVolume else 0f }
        }

        private fun sweep(canvas: Canvas, frames: Array<TransitionFrame>, x: (Float) -> Float, y: (Float) -> Float, outgoingSide: Boolean) {
            if (frames.none { (if (outgoingSide) it.outgoingFilter else it.incomingFilter) != null }) return
            dashed.color = if (outgoingSide) 0x77b0b0b5 else (SettingsKit.ACCENT and 0x00ffffff) or 0x77000000
            path.reset()
            var started = false
            val steps = frames.size - 1
            frames.forEachIndexed { i, f ->
                val filter = (if (outgoingSide) f.outgoingFilter else f.incomingFilter) ?: return@forEachIndexed
                val level = ((ln(filter.cutoffHz) - ln(20f)) / (ln(20_000f) - ln(20f))).toFloat()
                val px = x(i / steps.toFloat())
                val py = y(level)
                if (!started) {
                    path.moveTo(px, py)
                    started = true
                } else {
                    path.lineTo(px, py)
                }
            }
            if (started) canvas.drawPath(path, dashed)
        }

        private fun line(
            canvas: Canvas,
            frames: Array<TransitionFrame>,
            x: (Float) -> Float,
            y: (Float) -> Float,
            paint: Paint,
            alpha: Int,
            level: (TransitionFrame) -> Float,
        ) {
            path.reset()
            val steps = frames.size - 1
            frames.forEachIndexed { i, f ->
                val px = x(i / steps.toFloat())
                val py = y(level(f) * 0.92f)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            val before = paint.alpha
            paint.alpha = alpha
            canvas.drawPath(path, paint)
            paint.alpha = before
        }

        private fun spark(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            bars.color = SettingsKit.ACCENT
            path.reset()
            path.moveTo(cx, cy - r)
            path.quadTo(cx, cy, cx + r, cy)
            path.quadTo(cx, cy, cx, cy + r)
            path.quadTo(cx, cy, cx - r, cy)
            path.quadTo(cx, cy, cx, cy - r)
            path.close()
            canvas.drawPath(path, bars)
        }
    }
}
