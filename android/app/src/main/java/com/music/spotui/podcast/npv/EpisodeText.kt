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
package com.music.spotui.podcast.npv

import android.text.style.URLSpan
import androidx.core.text.HtmlCompat

/**
 * An episode's description as text, with the places a listener can tap: web addresses and the
 * times that name a moment of the episode. The marks are in rising order and do not overlap.
 */
data class EpisodeText(val text: String, val marks: List<Mark> = emptyList()) {

    /** A part of [text] from [start] up to [end] that can be tapped. */
    sealed interface Mark {
        val start: Int
        val end: Int
    }

    /** A web address; [address] always names its scheme. */
    data class Link(override val start: Int, override val end: Int, val address: String) : Mark

    /** A moment of the episode, [ms] after its beginning. */
    data class Time(override val start: Int, override val end: Int, val ms: Long) : Mark

    companion object {
        private val address = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"]+""")
        private val time = Regex("""(?<![\d:.])(?:\d{1,2}:)?\d{1,2}:\d{2}(?![\d:])""")
        private const val OPENING = "([{"
        private const val CLOSING = ")]}"
        private const val ENDING = ".,;:!?)]}'\"\u2019\u201d\u2026"

        /**
         * Reads [source], which is the HTML or the plain text of a description. A time counts as a
         * moment of the episode when it stands at the beginning or end of a line or in brackets, as
         * publishers write their lists of topics, and lies before the end at [durationMs] (0 when the
         * length is not known). A time inside a sentence, such as "live at 10:30", stays text.
         */
        fun of(source: String, durationMs: Long): EpisodeText {
            val links = mutableListOf<Link>()
            val raw: String
            if ('<' in source) {
                val html = HtmlCompat.fromHtml(source, HtmlCompat.FROM_HTML_MODE_LEGACY)
                raw = html.toString()
                for (span in html.getSpans(0, html.length, URLSpan::class.java)) {
                    val target = span.url?.trim().orEmpty()
                    if (target.startsWith("http://", true) || target.startsWith("https://", true)) {
                        links += Link(html.getSpanStart(span), html.getSpanEnd(span), target)
                    }
                }
            } else {
                raw = com.metrolist.spotify.HtmlEntities.decode(source)
            }
            // The empty lines around the text are left out, and the marks move with it.
            val lead = raw.length - raw.trimStart().length
            val text = raw.trim()
            val marks = links.mapNotNull { link ->
                val start = (link.start - lead).coerceIn(0, text.length)
                val end = (link.end - lead).coerceIn(0, text.length)
                if (start < end) link.copy(start = start, end = end) else null
            }.sortedBy { it.start }.toMutableList<Mark>()
            fun free(range: IntRange) = marks.none { it.start <= range.last && range.first < it.end }

            for (match in address.findAll(text)) {
                val shown = match.value.trimEnd { it in ENDING }
                val range = match.range.first until match.range.first + shown.length
                if (range.isEmpty() || !free(range)) continue
                marks += Link(range.first, range.last + 1, if (shown.startsWith("www.", true)) "https://$shown" else shown)
            }
            for (match in time.findAll(text)) {
                val ms = EpisodeParsers.clockMs(match.value) ?: continue
                if (durationMs in 1..ms) continue
                // A link whose text is a time leads to that moment.
                val over = marks.firstOrNull { it.start <= match.range.first && match.range.last < it.end }
                if (over is Link && text.substring(over.start, over.end).trim { it.isWhitespace() || it in OPENING || it in CLOSING } == match.value) {
                    marks[marks.indexOf(over)] = Time(over.start, over.end, ms)
                    continue
                }
                if (!free(match.range) || !namesMoment(text, match.range)) continue
                marks += Time(match.range.first, match.range.last + 1, ms)
            }
            return EpisodeText(text, marks.sortedBy { it.start })
        }

        private fun namesMoment(text: String, range: IntRange): Boolean {
            val before = text.getOrNull(range.first - 1)
            val after = text.getOrNull(range.last + 1)
            if (before != null && before in OPENING && after != null && (after in CLOSING || after == ' ' || after == '-' || after == '\u2013')) return true
            val lineStart = text.lastIndexOf('\n', range.first - 1) + 1
            val lineEnd = text.indexOf('\n', range.last + 1).let { if (it < 0) text.length else it }
            // List marks and brackets may stand between the time and the edge of its line.
            val head = text.substring(lineStart, range.first)
            val tail = text.substring(range.last + 1, lineEnd)
            if (Regex("(?i)^\\s*[ap]\\.?m\\b").containsMatchIn(tail)) return false
            return head.none { it.isLetterOrDigit() } || tail.none { it.isLetterOrDigit() }
        }
    }
}
