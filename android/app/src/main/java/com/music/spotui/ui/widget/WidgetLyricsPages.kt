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

package com.music.spotui.ui.widget

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import com.music.spotui.R

/**
 * What each placed widget was last drawn with, for the progress and lyrics updates. [lyrics]
 * is [WidgetLyricsPages.LYRICS_NONE], [WidgetLyricsPages.LYRICS_LINE] (the one-row player: one
 * line, long lines split into parts [lyricWidthPx] wide at [lyricTextPx]) or
 * [WidgetLyricsPages.LYRICS_BLOCK] (the current line with the next one below). [page], [key] and
 * [sung] record what the lyrics pages show now, so an update only sends a change and a new line
 * animates in on the other page. [clock] is what it shows of [WidgetClock].
 */
internal class DrawnWidget(
    val layoutId: Int,
    val progress: Boolean,
    val times: Boolean,
    val lyrics: Int,
    val lit: Int,
    val dim: Int,
    val lyricWidthPx: Float,
    val lyricTextPx: Float,
    val clock: Int,
) {
    var page = 0
    var key = ""
    var sung = Int.MIN_VALUE
    private var partsOf = -1
    private val parts = HashMap<Int, List<WidgetLyrics.Part>>()
    private val paint by lazy {
        android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = lyricTextPx
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
    }

    /** The parts of line [index] that fit this widget's lyrics line. */
    fun parts(index: Int, line: WidgetLyrics.Line): List<WidgetLyrics.Part> {
        val generation = WidgetLyrics.generation
        if (partsOf != generation) {
            parts.clear()
            partsOf = generation
        }
        return parts.getOrPut(index) { WidgetLyrics.split(line) { paint.measureText(it) <= lyricWidthPx } }
    }

    /** Takes over what the lyrics pages show from the widget's previous drawing with the same layout. */
    fun continueFrom(previous: DrawnWidget?) {
        if (previous == null || previous.layoutId != layoutId || previous.lyrics != lyrics) return
        page = previous.page
        key = previous.key
    }
}

/** Shows the synced lyrics on the pages of a widget: the lines, and the dots of a pause. */
internal object WidgetLyricsPages {
    const val LYRICS_NONE = 0

    const val LYRICS_LINE = 1

    const val LYRICS_BLOCK = 2

    /** [DrawnWidget.key] while the lyrics are hidden. */
    private const val HIDDEN = "hidden"

    /** The dots between two lines. They rest while the song is paused, or the home screen would draw without end. */
    fun showDots(views: RemoteViews, moving: Boolean, color: ColorStateList) {
        views.setBoolean(R.id.wgt_lyric_dots, "setIndeterminate", moving)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        views.setColorStateList(R.id.wgt_lyric_dots, "setIndeterminateTintList", color)
        views.setColorStateList(R.id.wgt_lyric_dots, "setProgressTintList", color)
    }

    /** The lyrics frame for [entry] at [positionMs] of the track. */
    fun frame(app: Context, entry: DrawnWidget, positionMs: Long): WidgetLyrics.Frame? {
        val lines = WidgetLyrics.current()
        val position = positionMs - WidgetLyrics.offset(app)
        return if (entry.lyrics == LYRICS_LINE) {
            WidgetLyrics.frame(lines, position) { index, line -> entry.parts(index, line) }
        } else {
            WidgetLyrics.frame(lines, position)
        }
    }

    /**
     * Writes [frame] into the lyrics pages of [views] and records it in [entry]. A new line or
     * part goes onto the hidden page, which the flipper then shows at once while the old page
     * drifts out; a newly sung word only recolours the shown page. With [full] everything is
     * written, for a complete redraw. Returns false when nothing changed.
     */
    fun show(views: RemoteViews, entry: DrawnWidget, frame: WidgetLyrics.Frame?, full: Boolean): Boolean {
        val line = entry.lyrics == LYRICS_LINE
        val hide = frame == null || (line && frame.key == WidgetLyrics.END)
        if (hide) {
            if (!full && entry.key == HIDDEN) return false
            entry.key = HIDDEN
            views.setViewVisibility(R.id.wgt_lyric_flip, View.GONE)
            if (line) views.setViewVisibility(R.id.wgt_subtitle, View.VISIBLE)
            return true
        }
        frame!!
        if (full || entry.key == HIDDEN) {
            views.setViewVisibility(R.id.wgt_lyric_flip, View.VISIBLE)
            if (line) views.setViewVisibility(R.id.wgt_subtitle, View.GONE)
        }
        if (frame.pause) {
            if (!full && entry.page == 2 && entry.key == frame.key) return false
            entry.key = frame.key
            entry.page = 2
            entry.sung = Int.MIN_VALUE
            // The larger forms show the line that comes next below the dots.
            if (!line) views.setTextViewText(R.id.wgt_lyric_d_next, frame.next.orEmpty())
            showPage(views, 2)
            return true
        }
        val same = frame.key == entry.key && entry.page != 2
        if (same && !full) {
            if (frame.sung == entry.sung) return false
            entry.sung = frame.sung
            views.setTextViewText(lyricText(entry.page), WidgetLyrics.styled(frame.text, frame.sung, entry.lit, entry.dim))
            return true
        }
        val target = if (same) entry.page else if (entry.page == 0) 1 else 0
        views.setTextViewText(lyricText(target), WidgetLyrics.styled(frame.text, frame.sung, entry.lit, entry.dim))
        if (!line) views.setTextViewText(if (target == 0) R.id.wgt_lyric_a_next else R.id.wgt_lyric_b_next, frame.next.orEmpty())
        showPage(views, target)
        entry.page = target
        entry.key = frame.key
        entry.sung = frame.sung
        return true
    }

    private fun lyricText(page: Int): Int = if (page == 0) R.id.wgt_lyric_a else R.id.wgt_lyric_b

    /**
     * Shows lyrics page [page] (0 and 1 hold lines, 2 holds the pause dots). The flipper has only
     * an out animation: the home screen applies this action again with every later update, and
     * showing the page that is already shown then changes nothing, so lines do not jump. An
     * earlier build used a layout transition, which slid the whole widget on One UI and drew the
     * old and new lines over each other.
     */
    private fun showPage(views: RemoteViews, page: Int) {
        views.setDisplayedChild(R.id.wgt_lyric_flip, page)
    }
}
