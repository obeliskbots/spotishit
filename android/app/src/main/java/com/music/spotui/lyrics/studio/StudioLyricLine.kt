/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The line model, word lift and held-word growth below are adapted from
 * BitChord (https://github.com/kushagrasinghx/BitChord, commit 06b6585,
 * shared/.../data/lyrics/LyricLine.kt, LyricGaps.kt and BackgroundVocals.kt),
 * GNU General Public License version 3. See NOTICE.md.
 */

package com.music.spotui.lyrics.studio

import com.music.spotui.lyrics.SpicyNativeMotion.INSTRUMENTAL_BREAK_MS

import org.json.JSONObject

/** One timed piece of a word, in characters of the word. */
class StudioSyllable(val startMs: Long, val endMs: Long, val startChar: Int, val endChar: Int)

/** A sung word: its time, its text, and the syllables inside it when the source has them. */
class StudioWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<StudioSyllable> = emptyList(),
) {
    /** How many characters of the word are sung at [positionMs], as a fraction. */
    fun charsSungAt(positionMs: Long): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (syllable.endMs - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * One row of lyrics. An empty [text] is an instrumental gap. [words] are empty for lines timed
 * only by their start; [sungUntilMs] is then the line's end when the source gives one.
 * [spans] are the character ranges of [words] inside [text]. [translation] is the line in the
 * listener's translation language, shown under it, when translation is on.
 */
class StudioLine(
    val timeMs: Long,
    val text: String,
    val words: List<StudioWord> = emptyList(),
    spans: List<IntRange>? = null,
    val sungUntilMs: Long? = null,
    val background: StudioLine? = null,
    val alignEnd: Boolean = false,
    val translation: String? = null,
) {
    val isGap: Boolean get() = text.isEmpty()
    val isWordSynced: Boolean get() = words.isNotEmpty()

    val wordSpans: List<IntRange> = spans ?: run {
        var offset = 0
        words.map { word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            offset = end
            start until end
        }
    }

    /** The timed pieces of the line in characters: syllables where known, otherwise words. */
    val sweepSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        words.flatMapIndexed { index, word ->
            val span = wordSpans[index]
            if (word.syllables.isEmpty()) listOf(span)
            else word.syllables.map { (span.first + it.startChar) until (span.first + it.endChar) }
        }
    }

    val hasKnownEnd: Boolean get() = words.isNotEmpty() || sungUntilMs != null

    val endMs: Long
        get() {
            val lead = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs
            return maxOf(lead, background?.endMs ?: lead)
        }

    /** First time at which the line looks different from before it started. */
    val animatesFromMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        minOf(timeMs, words.firstOrNull()?.startMs ?: timeMs)
    }

    /** Last time at which the line still moves; after it the line looks the same until replayed. */
    val animatesUntilMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        val settled = words.lastOrNull()?.let { it.endMs + RISE_MS.toLong() } ?: endMs
        val grown = growingWords.maxOfOrNull { it.restsAtMs } ?: Long.MIN_VALUE
        maxOf(endMs, settled, grown)
    }

    /**
     * The time to draw the line at for [positionMs]: the position itself while the line moves, and
     * one fixed time each for before it starts and after it has settled, when it always looks the same.
     */
    fun drawnTime(positionMs: Long): Long = when {
        positionMs < animatesFromMs -> animatesFromMs - 1
        positionMs > animatesUntilMs -> animatesUntilMs + 1
        else -> positionMs
    }

    fun isLifted(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        if (positionMs <= first.startMs) return false
        return positionMs < words.last().endMs + RISE_MS || isGrowing(positionMs)
    }

    /** How far word [index] is raised off the line at [positionMs], from 0 to 1. */
    fun wordLift(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val riseMs = (word.endMs - word.startMs).toFloat().coerceIn(RISE_MIN_MS, RISE_MS)
        val rising = ((positionMs - word.startMs) / riseMs).coerceIn(0f, 1f)
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smooth(minOf(rising, falling))
    }

    /** The settling part of [wordLift] only, shared by held words as they come to rest. */
    fun wordFall(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smooth(falling)
    }

    /** How many characters of the line are sung at [positionMs], as a fraction. */
    fun revealedChars(positionMs: Long): Float {
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        words.forEachIndexed { index, word ->
            val span = wordSpans[index]
            val start = span.first
            val end = span.last + 1
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) return start + word.charsSungAt(positionMs).coerceAtMost((end - start).toFloat())
            val next = words.getOrNull(index + 1)
            if (next != null && positionMs < next.startMs) {
                val gapStart = wordSpans[index + 1].first
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val through = (positionMs - word.endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
        }
        return text.length.toFloat()
    }

    /**
     * How many characters are lit at [positionMs] for a highlight [mode] from [StudioPrefs]:
     * the smooth sweep, every started word lit whole, or the whole line once it starts.
     */
    fun litChars(positionMs: Long, mode: Int): Float = when (mode) {
        StudioPrefs.SWEEP_LINE -> if (positionMs >= animatesFromMs) text.length.toFloat() else 0f
        StudioPrefs.SWEEP_WORD -> {
            val started = words.indexOfLast { it.startMs <= positionMs }
            when {
                words.isEmpty() -> revealedChars(positionMs)
                started < 0 -> 0f
                started == words.lastIndex -> text.length.toFloat()
                else -> (wordSpans[started].last + 1).toFloat()
            }
        }
        else -> revealedChars(positionMs)
    }

    /** This line with its letters changed to upper or lower case; lengths and timing are kept. */
    fun withCase(mode: Int): StudioLine {
        if (mode == StudioPrefs.CASE_AS_WRITTEN) return this
        val change: (String) -> String = { value ->
            val out = CharArray(value.length)
            for (i in value.indices) out[i] = if (mode == StudioPrefs.CASE_UPPER) value[i].uppercaseChar() else value[i].lowercaseChar()
            String(out)
        }
        return StudioLine(
            timeMs, change(text),
            words.map { StudioWord(it.startMs, it.endMs, change(it.text), it.syllables) },
            wordSpans, sungUntilMs, background?.withCase(mode), alignEnd, translation,
        )
    }

    val growingWords: List<GrowingWord> by lazy(LazyThreadSafetyMode.NONE) {
        words.mapIndexedNotNull { index, word -> if (word.canGrow()) GrowingWord(index, word) else null }
    }

    fun growingAt(index: Int): GrowingWord? = growingWords.firstOrNull { it.index == index }

    fun isGrowing(positionMs: Long): Boolean = growingWords.any { positionMs >= it.startMs && positionMs <= it.restsAtMs }

    /** This line without the parentheses that mark it as a backing vocal. */
    fun withoutBrackets(): StudioLine {
        if ('(' !in text && ')' !in text) return this
        val moved = IntArray(text.length + 1)
        val kept = StringBuilder()
        text.forEachIndexed { index, char ->
            moved[index] = kept.length
            if (char != '(' && char != ')') kept.append(char)
        }
        moved[text.length] = kept.length
        val lead = kept.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val trimmed = kept.toString().trim()
        val spans = wordSpans.map { span ->
            val from = (moved[span.first] - lead).coerceIn(0, trimmed.length)
            val to = (moved[(span.last + 1).coerceAtMost(text.length)] - lead).coerceIn(from, trimmed.length)
            from until to
        }
        val keptWords = ArrayList<StudioWord>()
        val keptSpans = ArrayList<IntRange>()
        words.forEachIndexed { index, word ->
            val span = spans[index]
            if (span.isEmpty()) return@forEachIndexed
            val wordText = trimmed.substring(span.first, span.last + 1)
            val syllables = if (word.syllables.isEmpty()) emptyList() else {
                val offset = wordSpans[index].first
                normalizedSyllables(
                    word.syllables.map {
                        StudioSyllable(
                            it.startMs, it.endMs,
                            (moved[(offset + it.startChar).coerceAtMost(text.length)] - lead - span.first).coerceIn(0, wordText.length),
                            (moved[(offset + it.endChar).coerceAtMost(text.length)] - lead - span.first).coerceIn(0, wordText.length),
                        )
                    },
                    wordText.length,
                )
            }
            keptWords += StudioWord(word.startMs, word.endMs, wordText, syllables)
            keptSpans += span
        }
        return StudioLine(timeMs, trimmed, keptWords, keptSpans, sungUntilMs, null, alignEnd)
    }
}

/**
 * The per-letter swell of a word held long enough to be carried: each letter grows, rises and
 * glows a little after the one before it, then settles back onto the line.
 */
class GrowingWord internal constructor(val index: Int, word: StudioWord) {
    val startMs: Long = word.startMs
    val endMs: Long = word.endMs
    private val chars: Int = word.text.length
    private val scalePeak = FloatArray(chars)
    private val shiftPeak = FloatArray(chars)
    private val risePeak = FloatArray(chars)
    private val bloomPeak = FloatArray(chars)
    val restsAtMs: Long

    init {
        val held = (endMs - startMs).coerceAtLeast(1L).toFloat()
        val earned = ((held - GROW_RAMP_MIN_MS) / (GROW_RAMP_MAX_MS - GROW_RAMP_MIN_MS)).coerceIn(0f, 1f).let { it * it * it }
        val decay = decayRate(chars, held)
        val bloomPace = minOf(GROW_BLOOM_PACE_MAX, held / GROW_BLOOM_PACE_MS)
        val bloomSpread = when {
            chars <= 3 -> GROW_BLOOM_SHORT
            chars >= 6 -> GROW_BLOOM_LONG
            else -> 1f
        }
        val base = if (chars <= 3) GROW_BASE_SHORT else GROW_BASE_LONG
        val liftPace = (held / GROW_LIFT_PACE_MS).coerceIn(GROW_LIFT_FLOOR, 1f)
        for (i in 0 until chars) {
            val place = if (chars > 1) i.toFloat() / (chars - 1) else 0f
            val reach = earned * (1f - place * decay)
            val scale = 1f + base + reach * GROW_SCALE_RANGE
            scalePeak[i] = scale * GROW_SCALE_TRIM
            bloomPeak[i] = (GROW_BLOOM_FLOOR + reach * GROW_BLOOM_RANGE) * bloomPace * bloomSpread
            risePeak[i] = ((scale - 1f) / GROW_SCALE_CEILING) * liftPace
            val centre = (i + 0.5f) / chars
            shiftPeak[i] = (centre - 0.5f) * 2f * (scale - 1f) * GROW_SHIFT_EM * GROW_SCALE_TRIM
        }
        val last = (chars - 1).coerceAtLeast(0) * GROW_STAGGER + GROW_SPAN
        restsAtMs = startMs + (held * last).toLong()
    }

    fun sampleInto(charIndex: Int, positionMs: Long, into: CharGrowth) {
        if (charIndex !in 0 until chars) {
            into.scale = 1f
            into.shift = 0f
            into.rise = GROW_REST
            into.bloom = 0f
            return
        }
        val span = (endMs - startMs).coerceAtLeast(1L).toFloat()
        val elapsed = positionMs - startMs - charIndex * span * GROW_STAGGER
        val phase = (elapsed / (span * GROW_SPAN)).coerceIn(0f, 1f)
        val peakScale = scalePeak[charIndex]
        when {
            phase < GROW_IN -> {
                val t = smooth(phase / GROW_IN)
                into.scale = 1f + (peakScale - 1f) * t
                into.shift = shiftPeak[charIndex] * t
                into.rise = risePeak[charIndex] * t
                into.bloom = bloomPeak[charIndex] * t
            }
            phase < GROW_HOLD -> {
                into.scale = peakScale
                into.shift = shiftPeak[charIndex]
                into.rise = risePeak[charIndex]
                into.bloom = bloomPeak[charIndex]
            }
            phase < GROW_OUT -> {
                val t = smooth((phase - GROW_HOLD) / (GROW_OUT - GROW_HOLD))
                into.scale = peakScale + (1f - peakScale) * t
                into.shift = shiftPeak[charIndex] * (1f - t)
                into.rise = risePeak[charIndex] + (GROW_REST - risePeak[charIndex]) * t
                into.bloom = bloomPeak[charIndex] * (1f - t)
            }
            else -> {
                into.scale = 1f
                into.shift = 0f
                into.rise = GROW_REST
                into.bloom = 0f
            }
        }
    }
}

/** One letter's state inside a [GrowingWord], reused between letters to avoid allocation. */
class CharGrowth {
    var scale: Float = 1f
    var shift: Float = 0f
    var rise: Float = 0f
    var bloom: Float = 0f
}

/** Adds a pause row before a late first line and in each long silence between lines. */
fun List<StudioLine>.withInstrumentalGaps(): List<StudioLine> {
    if (isEmpty()) return this
    val out = ArrayList<StudioLine>(size + 4)
    var coveredUntil = 0L
    var previousEndKnown = true
    for (line in this) {
        val nextVocal = minOf(line.timeMs, line.background?.timeMs ?: line.timeMs)
        if (previousEndKnown && nextVocal - coveredUntil >= INSTRUMENTAL_BREAK_MS) {
            out += StudioLine(coveredUntil, "", sungUntilMs = nextVocal, alignEnd = line.alignEnd)
        }
        out += line
        coveredUntil = maxOf(coveredUntil, line.endMs)
        previousEndKnown = line.hasKnownEnd
    }
    return out
}

/** Moves a trailing "(…)" of a line into a backing vocal under it, keeping word timing. */
fun List<StudioLine>.withBackgroundVocals(): List<StudioLine> = map { it.splitTrailingBracket() }

private fun StudioLine.splitTrailingBracket(): StudioLine {
    if (background != null || isGap) return this
    val open = bracketStart(text) ?: return this
    val lead = text.substring(0, open).trimEnd()
    val backing = text.substring(open).trim()
    if (lead.isEmpty() || !backing.any { it.isLetterOrDigit() }) return this
    if (words.isEmpty()) {
        return StudioLine(
            timeMs,
            lead,
            sungUntilMs = sungUntilMs,
            background = StudioLine(timeMs, backing, sungUntilMs = sungUntilMs, alignEnd = alignEnd),
            alignEnd = alignEnd,
            translation = translation,
        )
    }
    val split = wordSpans.indexOfFirst { it.first >= open }
    if (split <= 0) return this
    val backWords = words.drop(split)
    val backSpans = wordSpans.drop(split).map { (it.first - open)..(it.last - open) }
    return StudioLine(
        timeMs, lead, words.take(split), wordSpans.take(split), sungUntilMs,
        StudioLine(backWords.first().startMs, backing, backWords, backSpans, alignEnd = alignEnd),
        alignEnd, translation,
    )
}

private fun bracketStart(text: String): Int? {
    if (!text.endsWith(')')) return null
    var depth = 0
    for (index in text.indices.reversed()) {
        when (text[index]) {
            ')' -> depth++
            '(' -> {
                depth--
                if (depth == 0) return index.takeIf { it > 0 }
            }
        }
    }
    return null
}

/** Rows being sung at [positionMs]: the latest started line plus any earlier line still going. */
fun activeLyricRows(lines: List<StudioLine>, positionMs: Long): List<Int> {
    val latest = latestStartedRow(lines, positionMs)
    if (latest < 0) return emptyList()
    val out = ArrayList<Int>(2)
    for (index in 0..latest) {
        if (index == latest || stillSung(lines[index], positionMs)) out += index
    }
    return out
}

/**
 * The first entry of [activeLyricRows], or -1 when no line has started. It is worked out on
 * every drawn frame, so it walks the list without allocating.
 */
fun firstActiveRow(lines: List<StudioLine>, positionMs: Long): Int {
    val latest = latestStartedRow(lines, positionMs)
    if (latest < 0) return -1
    for (index in 0 until latest) if (stillSung(lines[index], positionMs)) return index
    return latest
}

/** The index of the last line that has started at [positionMs], or -1. */
private fun latestStartedRow(lines: List<StudioLine>, positionMs: Long): Int {
    var index = lines.size - 1
    while (index >= 0 && lines[index].timeMs > positionMs) index--
    return index
}

/** Whether an earlier [line] with a known end is still being sung at [positionMs]. */
private fun stillSung(line: StudioLine, positionMs: Long): Boolean =
    !line.isGap && (line.hasKnownEnd || line.background?.hasKnownEnd == true) &&
        line.timeMs <= positionMs && positionMs < line.endMs

/**
 * Every time at which something the lyric rows show can change from one state to another: a
 * line or backing vocal starting or ending, its words finishing, its animation starting or
 * settling, a held word starting or coming to rest, and the pause dots appearing or folding.
 * [backingLeadMs] is how early a backing vocal opens and [dotsHideMs] how long before the next
 * vocal the pause dots fold away. Between two neighbouring entries of the sorted result every
 * such state stays the same, so the rows only need to look at the time again when the next entry
 * is reached (see [boundaryFloor]); the word sweep itself still follows every frame.
 */
fun lyricTimeBoundaries(lines: List<StudioLine>, backingLeadMs: Long, dotsHideMs: Long): LongArray {
    val out = ArrayList<Long>(lines.size * 8)
    fun addLine(line: StudioLine) {
        out += line.timeMs
        out += line.endMs
        line.words.lastOrNull()?.endMs?.let { out += it }
        line.sungUntilMs?.let { out += it }
        out += line.animatesFromMs
        out += line.animatesUntilMs + 1
        for (word in line.growingWords) {
            out += word.startMs
            out += word.restsAtMs + 1
        }
    }
    for (line in lines) {
        addLine(line)
        if (line.isGap) out += line.endMs - dotsHideMs
        val backing = line.background ?: continue
        addLine(backing)
        addLine(backing.withoutBrackets())
        out += backing.timeMs - backingLeadMs
    }
    val sorted = out.toLongArray()
    sorted.sort()
    return sorted
}

/**
 * A stand-in for [positionMs] that only changes when [positionMs] passes an entry of
 * [boundaries]: the largest entry not after it, or one less than the first entry when it is
 * before all of them. Any comparison of the time against a boundary gives the same answer for
 * the stand-in as for [positionMs].
 */
fun boundaryFloor(boundaries: LongArray, positionMs: Long): Long {
    if (boundaries.isEmpty()) return 0L
    var low = 0
    var high = boundaries.size - 1
    if (positionMs < boundaries[0]) return boundaries[0] - 1
    while (low < high) {
        val middle = (low + high + 1) ushr 1
        if (boundaries[middle] <= positionMs) low = middle else high = middle - 1
    }
    return boundaries[low]
}

/**
 * Reads Spotishit's lyric JSON (see SpicyCatalog): `mode`, and `lines` with `text`, `roman`,
 * `start`, `end`, `opposite`, `background` and `words` as character ranges with times.
 * Syllables that follow one another with no space between them become one word. With
 * [romanized] the romanized text is used when the line has one.
 */
fun parseStudioLines(data: JSONObject?, romanized: Boolean): List<StudioLine> {
    val lines = data?.optJSONArray("lines") ?: return emptyList()
    val static = data.optString("mode") == "Static"
    val out = ArrayList<StudioLine>(lines.length())
    for (i in 0 until lines.length()) {
        val line = lines.optJSONObject(i) ?: continue
        val parsed = parseLine(line, romanized, static) ?: continue
        val backgrounds = line.optJSONArray("background")
        var backing: StudioLine? = null
        if (backgrounds != null) {
            val parts = (0 until backgrounds.length()).mapNotNull { index ->
                backgrounds.optJSONObject(index)?.let { parseLine(it, romanized, static, parsed.alignEnd) }
            }
            backing = mergeLines(parts)
        }
        out += if (backing == null) parsed
        else StudioLine(parsed.timeMs, parsed.text, parsed.words, parsed.wordSpans, parsed.sungUntilMs, backing, parsed.alignEnd, parsed.translation)
    }
    out.sortBy { it.timeMs }
    return out
}

private fun parseLine(line: JSONObject, romanized: Boolean, static: Boolean, alignEnd: Boolean? = null): StudioLine? {
    val roman = line.optString("roman").trim()
    val useRoman = romanized && roman.isNotEmpty() && roman != line.optString("text").trim()
    val text = (if (useRoman) line.optString("roman") else line.optString("text")).replace('\n', ' ')
    if (text.isBlank()) return null
    val start = if (static) 0L else line.optLong("start", -1L).coerceAtLeast(0L)
    val end = line.optLong("end", -1L)
    val opposite = alignEnd ?: line.optBoolean("opposite")
    // Only lead lines carry a translation; backing vocals are parsed with a fixed side.
    val translation = if (alignEnd == null) line.optString("translation").trim().takeIf { it.isNotEmpty() } else null
    val raw = line.optJSONArray("words")
    if (static || raw == null || raw.length() == 0) {
        val trimmed = text.trim()
        return StudioLine(start, trimmed, sungUntilMs = if (!static && end > start) end else null, alignEnd = opposite, translation = translation)
    }
    val fromKey = if (useRoman) "romanFrom" else "from"
    val toKey = if (useRoman) "romanTo" else "to"
    val pieces = ArrayList<IntArray>()
    val times = ArrayList<LongArray>()
    for (w in 0 until raw.length()) {
        val word = raw.optJSONObject(w) ?: continue
        val from = word.optInt(fromKey, -1)
        val to = word.optInt(toKey, -1)
        val ws = word.optLong("start", -1L)
        if (from < 0 || to <= from || to > text.length || ws < 0) continue
        pieces += intArrayOf(from, to)
        times += longArrayOf(ws, maxOf(ws, word.optLong("end", ws)))
    }
    if (pieces.isEmpty()) {
        val trimmed = text.trim()
        return StudioLine(start, trimmed, sungUntilMs = if (end > start) end else null, alignEnd = opposite, translation = translation)
    }
    // Leading spaces are dropped so the text and its ranges stay aligned.
    val lead = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    val shown = text.substring(lead).trimEnd()
    val words = ArrayList<StudioWord>()
    val spans = ArrayList<IntRange>()
    var group = ArrayList<Int>()
    fun flush() {
        if (group.isEmpty()) return
        val first = pieces[group.first()][0] - lead
        val last = pieces[group.last()][1] - lead
        if (first < 0 || last > shown.length || last <= first) {
            group = ArrayList()
            return
        }
        val wordText = shown.substring(first, last)
        val syllables = if (group.size < 2) emptyList() else normalizedSyllables(
            group.map { StudioSyllable(times[it][0], times[it][1], pieces[it][0] - lead - first, pieces[it][1] - lead - first) },
            wordText.length,
        )
        words += StudioWord(times[group.first()][0], times[group.last()][1], wordText, syllables)
        spans += first until last
        group = ArrayList()
    }
    for (index in pieces.indices) {
        if (group.isNotEmpty()) {
            val previousEnd = pieces[group.last()][1]
            val joined = pieces[index][0] == previousEnd && !text[previousEnd - 1].isWhitespace()
            if (!joined) flush()
        }
        group += index
    }
    flush()
    if (words.isEmpty()) return StudioLine(start, shown, sungUntilMs = if (end > start) end else null, alignEnd = opposite, translation = translation)
    return StudioLine(minOf(start, words.first().startMs), shown, words, spans, null, null, opposite, translation)
}

private fun mergeLines(parts: List<StudioLine>): StudioLine? {
    if (parts.isEmpty()) return null
    if (parts.size == 1) return parts[0]
    val text = StringBuilder()
    val words = ArrayList<StudioWord>()
    val spans = ArrayList<IntRange>()
    var until: Long? = null
    for (part in parts) {
        if (text.isNotEmpty()) text.append(' ')
        val offset = text.length
        text.append(part.text)
        part.words.forEachIndexed { index, word ->
            words += word
            val span = part.wordSpans[index]
            spans += (span.first + offset)..(span.last + offset)
        }
        part.sungUntilMs?.let { until = maxOf(until ?: it, it) }
    }
    val timed = words.isNotEmpty() && words.size == parts.sumOf { it.words.size } && parts.all { it.words.isNotEmpty() }
    return StudioLine(
        parts.minOf { it.timeMs }, text.toString(),
        if (timed) words else emptyList(), if (timed) spans else emptyList(),
        if (timed) null else (until ?: parts.maxOf { it.endMs }), null, parts[0].alignEnd,
    )
}

internal fun normalizedSyllables(parts: List<StudioSyllable>, length: Int): List<StudioSyllable> {
    val usable = parts.filter { it.endChar > it.startChar && it.startChar < length }.sortedBy { it.startChar }
    if (usable.size < 2) return emptyList()
    return usable.mapIndexed { index, part ->
        StudioSyllable(
            startMs = part.startMs,
            endMs = maxOf(part.startMs, part.endMs),
            startChar = if (index == 0) 0 else part.startChar,
            endChar = usable.getOrNull(index + 1)?.startChar ?: length,
        )
    }
}

private const val RISE_MS = 700f
private const val RISE_MIN_MS = 250f

private fun liftHeight(word: StudioWord): Float {
    val held = (word.endMs - word.startMs).toFloat()
    val through = ((held - LIFT_QUICK_MS) / (LIFT_HELD_MS - LIFT_QUICK_MS)).coerceIn(0f, 1f)
    return LIFT_FLOOR + (1f - LIFT_FLOOR) * smooth(through)
}

private const val LIFT_QUICK_MS = 150f
private const val LIFT_HELD_MS = 900f
private const val LIFT_FLOOR = 0.25f

internal fun smooth(fraction: Float) = fraction * fraction * (3f - 2f * fraction)

private fun StudioWord.canGrow(): Boolean {
    val length = text.length
    if (length == 0 || length > GROW_MAX_CHARS) return false
    if ('-' in text || text.any { it.isBlockScript() || it.isJoinedScript() }) return false
    val held = endMs - startMs
    return when {
        length == 1 -> held >= GROW_MIN_SOLO_MS
        length <= 3 -> held >= GROW_MIN_SHORT_MS + (length - 2) * GROW_SHORT_STEP_MS
        length == 4 -> held >= GROW_MIN_FOUR_MS
        else -> held >= GROW_MIN_LONG_MS && held >= length * GROW_MS_PER_CHAR
    }
}

private fun decayRate(length: Int, heldMs: Float): Float {
    val long = length > GROW_DECAY_LONG_CHARS
    val quick = heldMs < GROW_DECAY_QUICK_MS
    if (!long && !quick) return 0f
    var strength = 0f
    if (long) strength += minOf((length - GROW_DECAY_LONG_CHARS) / 5f, 1f) * GROW_DECAY_LONG
    if (quick) {
        val short = maxOf(0f, 1f - (heldMs - GROW_DECAY_QUICK_FLOOR_MS) / 400f)
        strength += short * if (length > 3) GROW_DECAY_QUICK else GROW_DECAY_QUICK_TINY
    }
    return minOf(strength, GROW_DECAY_MAX)
}

private fun Char.isBlockScript(): Boolean =
    this in '一'..'鿿' || this in '぀'..'ゟ' || this in '゠'..'ヿ' || this in '가'..'힯'

private fun Char.isJoinedScript(): Boolean = this in '֐'..'ࣿ'

private const val GROW_MAX_CHARS = 7
private const val GROW_MIN_SOLO_MS = 1_100L
private const val GROW_MIN_SHORT_MS = 1_360L
private const val GROW_SHORT_STEP_MS = 140L
private const val GROW_MIN_FOUR_MS = 1_050L
private const val GROW_MIN_LONG_MS = 900L
private const val GROW_MS_PER_CHAR = 200L
private const val GROW_DECAY_LONG_CHARS = 5
private const val GROW_DECAY_QUICK_MS = 1_200f
private const val GROW_DECAY_QUICK_FLOOR_MS = 800f
private const val GROW_DECAY_LONG = 0.4f
private const val GROW_DECAY_QUICK = 0.3f
private const val GROW_DECAY_QUICK_TINY = 0.1f
private const val GROW_DECAY_MAX = 0.7f
private const val GROW_STAGGER = 0.09f
private const val GROW_SPAN = 1.5f
private const val GROW_IN = 0.25f
private const val GROW_HOLD = 0.30f
private const val GROW_OUT = 0.75f
private const val GROW_REST = 1f
private const val GROW_RAMP_MIN_MS = 400f
private const val GROW_RAMP_MAX_MS = 3_000f
private const val GROW_BASE_SHORT = 0.05f
private const val GROW_BASE_LONG = 0.04f
private const val GROW_SCALE_RANGE = 0.08f
private const val GROW_SCALE_CEILING = 0.1f
private const val GROW_SCALE_TRIM = 0.98f
private const val GROW_SHIFT_EM = 25f / 34f
private const val GROW_BLOOM_FLOOR = 0.35f
private const val GROW_BLOOM_RANGE = 0.45f
private const val GROW_BLOOM_PACE_MS = 1_500f
private const val GROW_BLOOM_PACE_MAX = 1.1f
private const val GROW_BLOOM_SHORT = 0.85f
private const val GROW_BLOOM_LONG = 1.1f
private const val GROW_LIFT_PACE_MS = 2_000f
private const val GROW_LIFT_FLOOR = 0.3f
