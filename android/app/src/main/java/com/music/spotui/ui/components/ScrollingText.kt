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

import android.text.TextDirectionHeuristics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Moves a line of [text] that is wider than its place through it, [rounds] times: it rests for
 * [restMs], then moves at 30 dp a second until a second copy of it stands where it began. With no
 * rounds it stands at its beginning.
 *
 * It looks like `basicMarquee`, which moves the text in every frame of the display. A long title
 * then made every page draw 90 or 120 times a second while its song played; this one needs half as
 * many frames there (see [awaitTextFrame]). The text moves towards its own beginning, so that a Latin
 * title is read in order in an Arabic app too.
 */
fun Modifier.scrollingText(text: String, rounds: Int, restMs: Long = 1_200L): Modifier =
    this then ScrollingTextElement(text, rounds, restMs)

private data class ScrollingTextElement(val text: String, val rounds: Int, val restMs: Long) :
    ModifierNodeElement<ScrollingTextNode>() {
    override fun create() = ScrollingTextNode(this)

    override fun update(node: ScrollingTextNode) = node.follow(this)

    override fun InspectorInfo.inspectableProperties() {
        name = "scrollingText"
        properties["rounds"] = rounds
    }
}

private class ScrollingTextNode(private var what: ScrollingTextElement) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    /** The width of the text and of its place, in pixels. */
    private var width by mutableIntStateOf(0)
    private var room by mutableIntStateOf(0)
    private var moved by mutableFloatStateOf(0f)
    private var rtl = isRtl(what.text)
    private var scrolling: Job? = null

    fun follow(next: ScrollingTextElement) {
        what = next
        rtl = isRtl(next.text)
        start()
    }

    override fun onAttach() = start()

    override fun onDetach() {
        scrolling = null
        moved = 0f
    }

    private fun start() {
        scrolling?.cancel()
        moved = 0f
        val rounds = what.rounds
        val restMs = what.restMs
        scrolling = if (rounds <= 0) null else coroutineScope.launch {
            snapshotFlow { if (width > room) width + gap(room) else 0 }.collectLatest { way ->
                moved = 0f
                if (way == 0) return@collectLatest
                val perNano = with(requireDensity()) { SPEED.toPx() } / 1_000_000_000f
                repeat(rounds) {
                    delay(restMs)
                    val began = withFrameNanos { it }
                    var last = began
                    while (moved < way) {
                        last = awaitTextFrame(last) { now -> moved = ((now - began) * perNano).coerceAtMost(way.toFloat()) }
                    }
                    moved = 0f
                }
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val line = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
        width = line.width
        room = constraints.constrainWidth(line.width)
        return layout(room, line.height) { line.place(0, 0) }
    }

    override fun ContentDrawScope.draw() {
        if (width <= room) return drawContent()
        val (first, second) = scrolledPlaces(moved, width, room, rtl)
        clipRect {
            if (first < room && first + width > 0) translate(left = first.toFloat()) { this@draw.drawContent() }
            if (second < room && second + width > 0) translate(left = second.toFloat()) { this@draw.drawContent() }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) =
        measurable.maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.minIntrinsicHeight(Constraints.Infinity)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.maxIntrinsicHeight(Constraints.Infinity)
}

private val SPEED = 30.dp

private fun isRtl(text: String) = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)

/** The space between the text and its second copy. */
private fun gap(room: Int): Int = (room / 3f).roundToInt()

/**
 * Where the left edges of a line of [width] and of its second copy are in a place of [room] pixels,
 * after the line has [moved] towards its beginning: to the left, or to the right for a text that is
 * read from right to left ([rtl]).
 */
internal fun scrolledPlaces(moved: Float, width: Int, room: Int, rtl: Boolean): Pair<Int, Int> {
    val way = width + gap(room)
    val by = moved.roundToInt()
    return if (rtl) (room - width + by).let { it to it - way } else -by to way - by
}
