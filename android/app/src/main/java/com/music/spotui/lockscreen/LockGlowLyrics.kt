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

package com.music.spotui.lockscreen

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The lyric line of the lock screen glow.
 *
 * Only the line being sung is shown. Its text size is fitted to the line: short lines use the
 * largest size the user chose, longer lines get smaller until they fit the chosen number of rows.
 * Sung words light up from left to right with a glow in the cover's colour, word by word when the
 * lyrics carry word times and spread over the line otherwise. A new line fades in from slightly
 * below while the old one fades out upwards, both softly blurred during the change on Android 12
 * and later. Pauses longer than a moment show three dots that fill up until the next line.
 */
internal class LockGlowLyrics(private val density: Float, private val typeface: Typeface) {
    /** One lyric line: times in ms, and its timed words as `from, to, start, end` or null. */
    class Line(val start: Long, val end: Long, val text: String, val words: Array<LongArray>?)

    /** The user's layout choices (see [LockGlow.Setting]). */
    data class Style(
        val position: Int = 70,
        val size: Int = 30,
        val rows: Int = 3,
        val margin: Int = 32,
        val align: Int = 1,
        val glow: Int = 70,
    )

    private var key = ""
    private var lines = emptyList<Line>()
    private var style = Style()
    private var width = 0
    private var height = 0

    private val layouts = HashMap<Int, StaticLayout>()
    private val litPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = this@LockGlowLyrics.typeface; color = Color.WHITE }
    private val edgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = this@LockGlowLyrics.typeface; color = Color.WHITE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    /** The item on screen: a line index, [PAUSE_BASE] + index of the line before a pause, or [NONE]. */
    private var shown = NONE
    private var leaving = NONE
    private var changedAt = 0L
    private var leavingNode: RenderNode? = null
    private var shownNode: RenderNode? = null
    private var leavingTop = 0f
    private var leavingHeight = 0f
    private var snap = true

    private val pad = 36f * density

    fun setLines(songKey: String, songLines: List<Line>) {
        if (songKey == key && songLines.size == lines.size) return
        key = songKey
        lines = songLines
        layouts.clear()
        shown = NONE
        leaving = NONE
        snap = true
    }

    fun style(value: Style) {
        if (value == style) return
        style = value
        layouts.clear()
    }

    fun resize(newWidth: Int, newHeight: Int) {
        if (newWidth == width && newHeight == height) return
        width = newWidth
        height = newHeight
        layouts.clear()
    }

    /** Shows the current item at once on the next frame, without the change animation. */
    fun jump() {
        snap = true
    }

    fun release() {
        shownNode?.discardDisplayList()
        leavingNode?.discardDisplayList()
        layouts.clear()
    }

    private val textWidth: Int get() = max(1, (width - style.margin * density * 2f).toInt())
    private val left: Float get() = style.margin * density
    private val centerY: Float get() = height * style.position / 100f

    /**
     * Picks what to show at [at] ms: a line, a pause before the next line, or nothing. The choice
     * looks [ANTICIPATE_MS] ahead so a new line is already arriving when its singing starts. A
     * pause is chosen by the length of the whole gap, so the dots stay until the next line.
     */
    private fun itemAt(at: Long): Int {
        if (lines.isEmpty()) return NONE
        val ahead = at + ANTICIPATE_MS
        var low = 0
        var high = lines.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].start <= ahead) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (found < 0) return if (lines[0].start > PAUSE_MIN_MS) PAUSE_BASE - 1 else NONE
        val lineEnd = endOf(found)
        val next = lines.getOrNull(found + 1)
        if (next == null) return if (ahead > lineEnd + 2_500L) NONE else found
        if (next.start - lineEnd > PAUSE_MIN_MS + HOLD_MS && ahead > lineEnd + HOLD_MS) return PAUSE_BASE + found
        return found
    }

    /** When line [index] is over: its end time, but never sooner than 1.2 s after it starts. */
    private fun endOf(index: Int): Long = max(lines[index].end, lines[index].start + 1_200L)

    /** True when the song's lyrics carry word times; otherwise each line has one time. */
    private val wordTimed: Boolean get() = lines.any { it.words != null }

    private fun isPause(item: Int): Boolean = item != NONE && item >= PAUSE_BASE - 1

    /** Draws the current item at [at] ms. Returns true while a change is still animating. */
    fun draw(canvas: Canvas, alpha: Float, at: Long, uptime: Long, accent: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        val item = itemAt(at)
        if (item != shown) {
            if (snap) {
                leaving = NONE
            } else {
                // The node of the old item keeps its last picture while it fades out.
                leaving = shown
                val swap = leavingNode
                leavingNode = shownNode
                shownNode = swap
                leavingTop = topOf(shown)
                leavingHeight = heightOf(shown)
            }
            shown = item
            changedAt = uptime
        }
        snap = false
        val elapsed = (uptime - changedAt).toFloat()
        val hardware = canvas.isHardwareAccelerated
        val pauseLeaving = isPause(leaving)
        val outMs = if (pauseLeaving) BURST_MS else OUT_MS
        if (leaving != NONE && elapsed < outMs) {
            val p = elapsed / outMs
            if (pauseLeaving) {
                // The dots spread apart, grow and fade while the next line arrives.
                drawItem(canvas, leaving, at, uptime, accent, alpha, 0f, 1f, 6f * density * p, hardware, leavingNode, true, leavingTop, leavingHeight, elapsed, p)
            } else {
                val fade = 1f - p * p
                drawItem(canvas, leaving, at, uptime, accent, alpha * fade, -14f * density * easeOut(p), 1f - 0.03f * p, 10f * density * p, hardware, leavingNode, false, leavingTop, leavingHeight, elapsed, -1f)
            }
        } else {
            leaving = NONE
        }
        if (shown != NONE) {
            // Lines without word times bring their words in one by one, so the line as a whole
            // only needs a short fade; other items rise in as a whole.
            val cascade = shown in lines.indices && lines[shown].words == null
            val delay = if (pauseLeaving) BURST_MS * 0.25f else IN_DELAY_MS
            val p = ((elapsed - delay) / if (cascade) 160f else IN_MS).coerceIn(0f, 1f)
            val eased = easeOut(p)
            val entering = changedAt != 0L && p < 1f && !cascade
            drawItem(
                canvas, shown, at, uptime, accent,
                alpha * eased,
                if (entering) 18f * density * (1f - eased) else 0f,
                if (entering) 0.96f + 0.04f * eased else 1f,
                if (entering) 10f * density * (1f - eased) else 0f,
                hardware,
                shownNode ?: if (hardware) RenderNode("LockGlowLine").also { shownNode = it } else null,
                true,
                topOf(shown),
                heightOf(shown),
                elapsed - delay,
                -1f,
            )
        }
        return leaving != NONE || (shown != NONE && elapsed < 1_200f) || isPause(shown)
    }

    private fun easeOut(p: Float): Float {
        val inverse = 1f - p.coerceIn(0f, 1f)
        return 1f - inverse * inverse * inverse
    }

    private fun heightOf(item: Int): Float = when {
        item == NONE -> 0f
        item >= PAUSE_BASE - 1 -> DOT_RADIUS_DP * 7f * density
        else -> layoutOf(item)?.height?.toFloat() ?: 0f
    }

    private fun topOf(item: Int): Float = centerY - heightOf(item) / 2f

    private fun drawItem(
        canvas: Canvas,
        item: Int,
        at: Long,
        uptime: Long,
        accent: Int,
        alpha: Float,
        shift: Float,
        scale: Float,
        blur: Float,
        hardware: Boolean,
        node: RenderNode?,
        recordAgain: Boolean,
        top: Float,
        itemHeight: Float,
        since: Float,
        burst: Float,
    ) {
        if (alpha <= 0.004f) return
        val boxWidth = textWidth
        if (hardware && node != null) {
            if (recordAgain || !node.hasDisplayList()) {
                node.setPosition(0, 0, (boxWidth + pad * 2f).toInt(), (itemHeight + pad * 2f).toInt())
                val recording = node.beginRecording()
                try {
                    recording.translate(pad, pad)
                    paintItem(recording, item, at, uptime, accent, itemHeight, since, burst)
                } finally {
                    node.endRecording()
                }
            }
            node.translationX = left - pad
            node.translationY = top - pad + shift
            node.pivotX = pad + boxWidth / 2f
            node.pivotY = pad + itemHeight / 2f
            node.scaleX = scale
            node.scaleY = scale
            node.alpha = alpha.coerceIn(0f, 1f)
            if (Build.VERSION.SDK_INT >= 31) {
                node.setRenderEffect(if (blur > 0.5f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL) else null)
            }
            canvas.drawRenderNode(node)
        } else {
            val saved = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha.coerceIn(0f, 1f) * 255).toInt())
            canvas.translate(left, top + shift)
            canvas.scale(scale, scale, boxWidth / 2f, itemHeight / 2f)
            paintItem(canvas, item, at, uptime, accent, itemHeight, since, burst)
            canvas.restoreToCount(saved)
        }
    }

    private fun paintItem(target: Canvas, item: Int, at: Long, uptime: Long, accent: Int, itemHeight: Float, since: Float, burst: Float) {
        if (item in lines.indices) {
            if (lines[item].words != null) paintLine(target, item, at, accent) else paintCascade(target, item, uptime, accent, since)
        } else {
            val before = item - PAUSE_BASE
            val from = if (before < 0) 0L else endOf(before)
            val to = lines.getOrNull(before + 1)?.start ?: (from + 5_000L)
            val progress = ((at - from).toFloat() / max(1L, to - from)).coerceIn(0f, 1f)
            paintPause(target, progress, itemHeight, uptime, since, burst, accent)
        }
    }

    /** The fitted layout of line [index]: the largest size up to the chosen one that fits the rows. */
    private fun layoutOf(index: Int): StaticLayout? {
        if (index !in lines.indices) return null
        layouts[index]?.let { return it }
        val text = lines[index].text
        val alignment = when (style.align) {
            0 -> Layout.Alignment.ALIGN_NORMAL
            2 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        var size = style.size.toFloat()
        var built: StaticLayout
        while (true) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = this@LockGlowLyrics.typeface
                color = Color.WHITE
                textSize = size * this@LockGlowLyrics.density
            }
            built = StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
                .setAlignment(alignment)
                .setLineSpacing(0f, 1.04f)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
                .build()
            if (built.lineCount <= style.rows || size <= MIN_SP) break
            size -= 1f
        }
        layouts[index] = built
        return built
    }

    /**
     * Draws line [index]: the whole line dim, then each row's sung part bright. Fully sung text is
     * drawn with the glow; the word being sung fades in across a soft edge.
     */
    private fun paintLine(target: Canvas, index: Int, at: Long, accent: Int) {
        val layout = layoutOf(index) ?: return
        val line = lines[index]
        val base = layout.paint
        base.alpha = (255 * UNSUNG_ALPHA).toInt()
        base.shader = null
        layout.draw(target)
        base.alpha = 255

        litPaint.textSize = base.textSize
        edgePaint.textSize = base.textSize
        val glowRadius = (4f + 14f * style.glow / 100f) * density
        if (style.glow > 0) {
            litPaint.setShadowLayer(glowRadius, 0f, 0f, Color.argb((style.glow * 2.3f).toInt().coerceIn(0, 230), Color.red(accent), Color.green(accent), Color.blue(accent)))
        } else {
            litPaint.clearShadowLayer()
        }
        val text = line.text
        val edge = 20f * density
        for (row in 0 until layout.lineCount) {
            val rowStart = layout.getLineStart(row)
            val rowEnd = layout.getLineVisibleEnd(row)
            if (rowEnd <= rowStart) continue
            // How far this row is sung: whole characters, then the partly sung character's share.
            val sung = sungCharacters(line, rowStart, rowEnd, at)
            if (sung <= 0f) break
            val whole = min(rowEnd, rowStart + sung.toInt())
            val baseline = layout.getLineBaseline(row).toFloat()
            val x = layout.getPrimaryHorizontal(rowStart)
            if (whole > rowStart) {
                target.drawTextRun(text, rowStart, whole, rowStart, rowEnd, x, baseline, false, litPaint)
            }
            if (whole < rowEnd) {
                val fraction = sung - sung.toInt()
                val from = layout.getPrimaryHorizontal(whole)
                val to = if (whole + 1 >= rowEnd) layout.getLineRight(row) else layout.getPrimaryHorizontal(whole + 1)
                val front = from + (to - from) * fraction
                val saved = target.save()
                target.clipRect(from - 1f, layout.getLineTop(row).toFloat(), front + edge, layout.getLineBottom(row).toFloat())
                edgePaint.shader = LinearGradient(front, 0f, front + edge, 0f, Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                target.drawTextRun(text, rowStart, rowEnd, rowStart, rowEnd, x, baseline, false, edgePaint)
                target.restoreToCount(saved)
                edgePaint.shader = null
                break
            }
        }
    }

    /**
     * Draws line [index], which has no word times, as a whole: its words rise into place one after
     * another over at most [CASCADE_MS], each from a little below and slightly smaller, and the line
     * then stays fully lit with a slowly breathing glow. Nothing is highlighted word by word,
     * because there are no word times to follow.
     */
    private fun paintCascade(target: Canvas, index: Int, uptime: Long, accent: Int, since: Float) {
        val layout = layoutOf(index) ?: return
        val text = lines[index].text
        litPaint.textSize = layout.paint.textSize
        val breathe = 0.8f + 0.2f * sin(uptime / 650f)
        if (style.glow > 0) {
            litPaint.setShadowLayer(
                (4f + 14f * style.glow / 100f) * density,
                0f,
                0f,
                Color.argb((style.glow * 2.3f * breathe).toInt().coerceIn(0, 230), Color.red(accent), Color.green(accent), Color.blue(accent)),
            )
        } else {
            litPaint.clearShadowLayer()
        }
        val ranges = ArrayList<IntArray>()
        var start = -1
        for (i in 0..text.length) {
            val space = i == text.length || text[i] == ' '
            if (!space && start < 0) start = i
            if (space && start >= 0) {
                ranges += intArrayOf(start, i)
                start = -1
            }
        }
        val stagger = if (ranges.size <= 1) 0f else min(WORD_STAGGER_MS, (CASCADE_MS - WORD_IN_MS) / (ranges.size - 1))
        val rise = 16f * density
        for ((k, range) in ranges.withIndex()) {
            val t = ((since - k * stagger) / WORD_IN_MS).coerceIn(0f, 1f)
            if (t <= 0f) break
            val row = layout.getLineForOffset(range[0])
            val rowStart = layout.getLineStart(row)
            val rowEnd = layout.getLineVisibleEnd(row)
            val x = layout.getPrimaryHorizontal(range[0])
            val baseline = layout.getLineBaseline(row).toFloat()
            val wordWidth = litPaint.measureText(text, range[0], range[1])
            val eased = easeOut(t)
            val scale = 0.86f + 0.14f * backOut(t)
            litPaint.alpha = (255 * eased).toInt()
            val saved = target.save()
            target.translate(0f, rise * (1f - eased))
            target.scale(scale, scale, x + wordWidth / 2f, baseline - litPaint.textSize * 0.35f)
            target.drawTextRun(text, range[0], range[1], rowStart, max(rowEnd, range[1]), x, baseline, false, litPaint)
            target.restoreToCount(saved)
        }
        litPaint.alpha = 255
    }

    /** Ease-out with a small overshoot, for a soft settle. */
    private fun backOut(p: Float): Float {
        val t = p.coerceIn(0f, 1f) - 1f
        val c = 1.4f
        return 1f + (c + 1f) * t * t * t + c * t * t
    }

    /**
     * Number of characters of `[rowStart, rowEnd)` sung at [at], with the fraction of the
     * character being sung after the decimal point.
     */
    private fun sungCharacters(line: Line, rowStart: Int, rowEnd: Int, at: Long): Float {
        val count = rowEnd - rowStart
        val words = line.words
        if (words != null && words.isNotEmpty()) {
            var sung = 0f
            for (word in words) {
                val from = word[0].toInt()
                val to = word[1].toInt()
                if (to <= rowStart) continue
                if (from >= rowEnd) break
                val start = word[2]
                val end = max(word[3], start + 1)
                if (at < start) break
                val share = ((at - start).toFloat() / (end - start)).coerceIn(0f, 1f)
                val first = max(from, rowStart)
                val last = min(to, rowEnd)
                sung = (first - rowStart) + (last - first) * share
                if (share < 1f) break
                // Fully sung words also light the space after them.
                if (last < rowEnd && last + 1 <= rowEnd) sung = (last - rowStart).toFloat()
            }
            return sung.coerceIn(0f, count.toFloat())
        }
        // Without word times the line is spread evenly over its time.
        val span = max(line.end - line.start, 600L).coerceAtMost(800L + line.text.length * 90L)
        val progress = ((at - line.start).toFloat() / span).coerceIn(0f, 1f)
        val before = rowStart.toFloat()
        val total = line.text.length.toFloat()
        return (progress * total - before).coerceIn(0f, count.toFloat())
    }

    /**
     * Three dots for a pause. They pop in one after another. For songs with word times they fill
     * up in turn over the pause, like the words do; for other songs they float gently around their
     * places. When the next line comes, [burst] goes from 0 to 1: the dots spread apart, grow, rise
     * and fade, glowing in the cover's colour.
     */
    private fun paintPause(target: Canvas, progress: Float, itemHeight: Float, uptime: Long, since: Float, burst: Float, accent: Int) {
        val radius = DOT_RADIUS_DP * density
        val spacing = radius * 3.4f
        val total = spacing * 2f + radius * 2f
        val startX = when (style.align) {
            0 -> radius
            2 -> textWidth - total + radius
            else -> (textWidth - total) / 2f + radius
        }
        val floating = !wordTimed
        val time = uptime / 1000f
        val leaving = burst >= 0f
        val b = if (leaving) easeOut(burst) else 0f
        if (style.glow > 0) {
            dotPaint.setShadowLayer(
                (6f + 10f * style.glow / 100f + 10f * b) * density,
                0f,
                0f,
                Color.argb((style.glow * 2f).toInt().coerceIn(0, 200), Color.red(accent), Color.green(accent), Color.blue(accent)),
            )
        } else {
            dotPaint.clearShadowLayer()
        }
        for (dot in 0 until 3) {
            // Leaving dots are already in place; only new ones pop in.
            val appear = if (leaving) 1f else backOut(((since - dot * 90f) / 380f).coerceIn(0f, 1f))
            var x = startX + dot * spacing
            var y = itemHeight / 2f
            var size = radius * appear
            var alpha: Float
            if (floating) {
                // Small sideways drift keeps the dots apart; most of the float is up and down.
                x += sin(time * 0.9f + dot * 2.1f) * 3.5f * density
                y += sin(time * 1.25f + dot * 1.7f + 1.3f) * 8f * density
                size *= 1f + 0.12f * sin(time * 2.2f + dot * 1.9f)
                alpha = 0.7f + 0.3f * (0.5f + 0.5f * sin(time * 1.8f + dot * 2.4f))
            } else {
                val fill = (progress * 3f - dot).coerceIn(0f, 1f)
                size *= 1f + 0.08f * sin(time * 2.6f)
                alpha = 0.28f + 0.72f * fill
            }
            if (leaving) {
                x += (dot - 1) * spacing * 1.6f * b
                y -= (if (dot == 1) 16f else 8f) * density * b
                size *= 1f + 0.9f * b
                alpha *= (1f - b) * (1f - b)
            }
            dotPaint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
            if (size > 0.2f) target.drawCircle(x, y, size, dotPaint)
        }
        dotPaint.alpha = 255
    }

    /** Draws the title and artist where the lyrics would be, for songs without synced lyrics. */
    fun drawTitle(canvas: Canvas, alpha: Float, title: String, artist: String, accent: Int) {
        if (width <= 0 || height <= 0) return
        val chosen = style
        val alignment = when (chosen.align) {
            0 -> Layout.Alignment.ALIGN_NORMAL
            2 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = this@LockGlowLyrics.typeface
            color = Color.WHITE
            textSize = min(chosen.size, 30) * this@LockGlowLyrics.density
            this.alpha = (alpha * 255).toInt()
            if (chosen.glow > 0) setShadowLayer((4f + 12f * chosen.glow / 100f) * this@LockGlowLyrics.density, 0f, 0f, Color.argb((chosen.glow * 2f * alpha).toInt().coerceIn(0, 200), Color.red(accent), Color.green(accent), Color.blue(accent)))
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = this@LockGlowLyrics.typeface
            color = Color.WHITE
            textSize = min(chosen.size, 30) * 0.6f * this@LockGlowLyrics.density
            this.alpha = (alpha * 190).toInt()
        }
        val titleLayout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, textWidth)
            .setAlignment(alignment).setIncludePad(false).setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        val artistLayout = StaticLayout.Builder.obtain(artist, 0, artist.length, artistPaint, textWidth)
            .setAlignment(alignment).setIncludePad(false).setMaxLines(1).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        val gap = 6f * density
        val total = titleLayout.height + gap + artistLayout.height
        var y = centerY - total / 2f
        canvas.save(); canvas.translate(left, y); titleLayout.draw(canvas); canvas.restore()
        y += titleLayout.height + gap
        canvas.save(); canvas.translate(left, y); artistLayout.draw(canvas); canvas.restore()
    }

    private companion object {
        const val NONE = Int.MIN_VALUE
        const val PAUSE_BASE = 1_000_000
        const val MIN_SP = 15f
        const val UNSUNG_ALPHA = 0.38f
        /** A line stays after its end this long before a pause replaces it. */
        const val HOLD_MS = 700L
        /** Shorter gaps than this keep the previous line instead of showing the dots. */
        const val PAUSE_MIN_MS = 2_400L
        const val OUT_MS = 300f
        const val IN_MS = 420f
        const val IN_DELAY_MS = 70f
        const val DOT_RADIUS_DP = 6f
        /** How far ahead the next line is chosen, so it arrives as its singing starts. */
        const val ANTICIPATE_MS = 140L
        const val BURST_MS = 480f
        const val WORD_IN_MS = 380f
        const val WORD_STAGGER_MS = 60f
        const val CASCADE_MS = 900f
    }
}
