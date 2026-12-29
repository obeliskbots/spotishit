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
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.SpicyData
import org.json.JSONObject

/**
 * The synced lyrics of the current track, for the lyrics area of the widgets. They are loaded
 * through [SpicyData], the same source and cache as the lyrics screen and the lock screen, keyed by
 * the track's catalog ID and length. Line times are kept, and word times when the lyrics have them,
 * so the widgets can light each word as it is sung. Lyrics without times give nothing, and the
 * widgets show the artist instead.
 *
 * [frame] works out what the lyrics area shows at a moment and how long that stays true, so the
 * widgets update exactly when the next word, part or line starts rather than on a fixed timer.
 */
internal object WidgetLyrics {
    private const val TAG = "SpotishitWidgets"

    /**
     * A line or part is chosen this long before its start. The new line is shown at once (only
     * the old one animates out), and on the S25 the home screen drew an update within about
     * 100 ms of it being sent, so the line appears as it starts to be sung.
     */
    const val LINE_LEAD_MS = 150L

    /** A word is lit this long before its start, which covers the home screen's apply delay. */
    const val WORD_LEAD_MS = 100L

    /** A pause longer than this between lines shows the pause dots. */
    private const val GAP_MS = 3_500L

    /** A line counts as sung until this long after its end. */
    private const val LINGER_MS = 600L

    /** Longest wait the ticker is told about; it checks again after this anyway. */
    private const val MAX_WAIT_MS = 1_000L

    /** One timed word: the characters [from] to [to] of its line, sung from [start] to [end]. */
    class Word(val from: Int, val to: Int, val start: Long, val end: Long)

    /** One line: its start and end in milliseconds, its text and its timed words (may be empty). */
    class Line(val start: Long, val end: Long, val text: String, val words: List<Word> = emptyList())

    /** A part of a line that fits a one-line widget: the characters [from] to [to], shown from [start]. */
    class Part(val from: Int, val to: Int, val start: Long)

    /**
     * What the lyrics area shows: the [text] of the current line (or of its current part), with the
     * first [sung] characters lit (-1 lights the whole text), the [next] line, and [pause] when the
     * pause dots are shown instead. [key] names the line or part, so a change of it animates in.
     * [waitMs] is how long this frame stays current.
     */
    class Frame(
        val key: String,
        val text: String,
        val sung: Int,
        val next: String?,
        val pause: Boolean,
        val waitMs: Long,
        val startMs: Long = 0L,
    )

    /** The [Frame.key] after the last line: the outro, where one-line widgets show the artist again. */
    const val END = "pause:end"

    @Volatile
    private var key = ""

    @Volatile
    private var lines: List<Line> = emptyList()

    /** Changes whenever other lyrics are loaded, so cached line parts can be dropped. */
    @Volatile
    var generation = 0
        private set

    /**
     * Makes sure the lyrics of the given track are loaded or being loaded. [loaded] runs when they
     * arrive, on any thread. Does nothing when the track is the one already loaded.
     */
    fun want(context: Context, trackId: String, title: String, artist: String, durationMs: Long, loaded: () -> Unit) {
        if (title.isBlank()) return
        val wanted = "$trackId|$title|$artist"
        if (wanted == key) return
        key = wanted
        lines = emptyList()
        generation++
        ask(context, wanted, trackId, title, artist, durationMs, loaded)
    }

    /**
     * Asks again for the lyrics of the given track, keeping the lines shown until the answer
     * arrives, when it is the track already loaded. Called by the widget owner after it checked
     * that a placed widget still shows lyrics for the playing track. Returns whether it asked.
     */
    fun reload(context: Context, trackId: String, title: String, artist: String, durationMs: Long, loaded: () -> Unit): Boolean {
        val wanted = "$trackId|$title|$artist"
        if (title.isBlank() || wanted != key) return false
        ask(context, wanted, trackId, title, artist, durationMs, loaded)
        return true
    }

    /** Sends a lyrics request; the arguments of [SpicyData.request]. Replaced in unit tests. */
    internal var requester: (Context, String, String, String, Long, SpicyData.Callback) -> Unit = { context, track, title, artist, durationMs, callback ->
        SpicyData.request(context, track, title, artist, "", durationMs, callback)
    }

    private fun ask(context: Context, wanted: String, trackId: String, title: String, artist: String, durationMs: Long, loaded: () -> Unit) {
        val track = if (trackId.isNotBlank()) "spotify:track:$trackId" else ""
        runCatching {
            requester(context.applicationContext, track, title, artist, durationMs, SpicyData.Callback { data, _, _ ->
                if (key != wanted) return@Callback
                // The listener's timing for this song, set on its lyrics screen, applies here too.
                val songOffset = LyricsTrackOffsets.get(context, LyricsTrackOffsets.song(track, title, artist)).toLong()
                val shown = if (songOffset == 0L || data == null) data
                else runCatching { com.music.spotui.lyrics.LyricsTiming.shifted(data, songOffset) }.getOrDefault(data)
                val parsed = shown?.let { runCatching { parse(it) }.getOrNull() }.orEmpty()
                if (parsed.isEmpty()) {
                    if (key == wanted) key = ""
                    return@Callback
                }
                lines = parsed
                generation++
                loaded()
            })
        }.onFailure {
            if (key == wanted) key = ""
            Log.w(TAG, "Widget lyrics were not requested: ${it.javaClass.simpleName}")
        }
    }

    /** True when synced lines are loaded for the current track. */
    fun ready(): Boolean = lines.isNotEmpty()

    /** The loaded lines. */
    fun current(): List<Line> = lines

    /** The lyrics offset from the lyrics settings, in milliseconds. */
    fun offset(context: Context): Long = runCatching {
        context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).getInt("spicy_lyrics_offset", 0)
    }.getOrDefault(0).coerceIn(-2000, 2000).toLong()

    /**
     * The frame of [lines] at [positionMs]. [split] breaks a line into parts that fit a one-line
     * widget; without it whole lines are shown with the next line below. Pure, for unit tests.
     */
    fun frame(lines: List<Line>, positionMs: Long, split: ((Int, Line) -> List<Part>)? = null): Frame? {
        if (lines.isEmpty()) return null
        // Before the first line (the intro) and in long pauses the dots are shown.
        val at = positionMs + LINE_LEAD_MS
        val wordAt = positionMs + WORD_LEAD_MS
        var index = -1
        for (i in lines.indices) {
            if (lines[i].start <= at) index = i else break
        }
        if (index < 0) {
            val first = lines[0]
            val wait = (first.start - at).coerceIn(1L, MAX_WAIT_MS)
            return Frame("pause:intro", "", 0, if (split == null) first.text else null, true, wait, 0L)
        }
        val line = lines[index]
        val next = lines.getOrNull(index + 1)
        val ended = at > line.end + LINGER_MS
        if (ended && next == null) return Frame(END, "", 0, null, true, MAX_WAIT_MS)
        if (ended && next != null && next.start - at > 0 && next.start - line.end > GAP_MS) {
            val wait = (next.start - at).coerceIn(1L, MAX_WAIT_MS)
            return Frame("pause:$index", "", 0, if (split == null) next.text else null, true, wait, line.end + LINGER_MS)
        }
        var waits = Long.MAX_VALUE
        next?.let { waits = minOf(waits, it.start - at) }
        if (!ended && next != null && next.start - line.end > GAP_MS) waits = minOf(waits, line.end + LINGER_MS + 1 - at)

        var from = 0
        var to = line.text.length
        var partIndex = 0
        var startMs = line.start
        if (split != null) {
            val parts = split(index, line)
            if (parts.isNotEmpty()) {
                var chosen = 0
                for (p in parts.indices) if (parts[p].start <= at) chosen = p
                partIndex = chosen
                from = parts[chosen].from
                to = parts[chosen].to
                startMs = parts[chosen].start
                parts.getOrNull(chosen + 1)?.let { waits = minOf(waits, it.start - at) }
            }
        }
        var sung = -1
        if (line.words.isNotEmpty()) {
            var lit = 0
            for (word in line.words) {
                if (word.start <= wordAt) {
                    lit = maxOf(lit, word.to)
                } else {
                    waits = minOf(waits, word.start - wordAt)
                    break
                }
            }
            sung = (lit - from).coerceIn(0, to - from)
        }
        val text = line.text.substring(from, to).trim()
        // Trimming moves the text start when the part began with spaces.
        val leading = line.text.substring(from, to).length - line.text.substring(from, to).trimStart().length
        if (sung > 0) sung = (sung - leading).coerceIn(0, text.length)
        val wait = if (waits == Long.MAX_VALUE) MAX_WAIT_MS else waits.coerceIn(1L, MAX_WAIT_MS)
        return Frame("$index:$partIndex", text, sung, if (split == null) next?.text else null, false, wait, startMs)
    }

    /**
     * Splits [line] into parts of whole words that each satisfy [fits]. A part starts when its
     * first word is sung, or, without word times, at its share of the line's length.
     */
    fun split(line: Line, fits: (String) -> Boolean): List<Part> {
        val text = line.text
        if (fits(text)) return listOf(Part(0, text.length, line.start))
        val bounds = ArrayList<Pair<Int, Int>>()
        var start = 0
        var lastBreak = -1
        var i = 0
        while (i <= text.length) {
            val atEnd = i == text.length
            if (atEnd || text[i] == ' ') {
                if (!fits(text.substring(start, i)) && lastBreak > start) {
                    bounds += start to lastBreak
                    start = lastBreak + 1
                }
                lastBreak = i
            }
            i++
        }
        if (start < text.length) bounds += start to text.length
        val span = (line.end - line.start).coerceAtLeast(1L)
        return bounds.map { (from, to) ->
            val word = line.words.firstOrNull { it.to > from }
            val begin = if (word != null && line.words.isNotEmpty()) {
                word.start
            } else {
                line.start + span * from / text.length.coerceAtLeast(1)
            }
            Part(from, to, maxOf(line.start, begin))
        }
    }

    /** [text] with the first [sung] characters in [lit] and the rest in [dim]; -1 lights it all. */
    fun styled(text: String, sung: Int, lit: Int, dim: Int): CharSequence {
        if (sung < 0 || text.isEmpty()) {
            return SpannableString(text).apply { setSpan(ForegroundColorSpan(lit), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        val cut = sung.coerceIn(0, text.length)
        return SpannableString(text).apply {
            if (cut > 0) setSpan(ForegroundColorSpan(lit), 0, cut, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (cut < length) setSpan(ForegroundColorSpan(dim), cut, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** The timed lines of lyrics data, or an empty list for lyrics without times. */
    internal fun parse(data: JSONObject): List<Line> {
        if (data.optString("mode") == "Static") return emptyList()
        val source = data.optJSONArray("lines") ?: return emptyList()
        val out = ArrayList<Line>(source.length())
        for (index in 0 until source.length()) {
            val line = source.optJSONObject(index) ?: continue
            val start = line.optLong("start", -1L)
            if (start < 0L) return emptyList()
            val raw = line.optString("text")
            val text = raw.trim()
            if (text.isEmpty()) continue
            val shift = raw.length - raw.trimStart().length
            val words = ArrayList<Word>()
            val timed = line.optJSONArray("words")
            if (timed != null) {
                for (w in 0 until timed.length()) {
                    val word = timed.optJSONObject(w) ?: continue
                    val from = (word.optInt("from", -1) - shift).coerceIn(0, text.length)
                    val to = (word.optInt("to", -1) - shift).coerceIn(0, text.length)
                    val wordStart = word.optLong("start", -1L)
                    if (wordStart < 0L || to <= from) continue
                    words += Word(from, to, wordStart, maxOf(wordStart, word.optLong("end", wordStart)))
                }
                words.sortBy { it.start }
            }
            out += Line(start, maxOf(start, line.optLong("end", start)), text, words)
        }
        return out
    }
}
