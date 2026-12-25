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
package com.music.spotui.orpheon

import android.util.Log
import com.music.spotui.stream.LyricsSwitches
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lyrics from Orpheon extensions: the `lyrics` hook (action `lyrics.provide`) as one more lyrics
 * source, and the `lyrics-romanize` hook (action `lyrics.romanize`), which writes the Latin-script
 * reading of lines in other scripts.
 *
 * A `lyrics` answer is `{ provider?, synced?, lines: [{ time, end?, text, words?: [{ time, end?,
 * text }], translation?, romanization?, voice?, background? }], translationLanguage? }` or
 * `{ provider?, plain }`; it becomes Spotishit's lyrics JSON (`mode`, `lines` with `start`,
 * `end`, `text`, `roman`, `words` as character ranges, `opposite`, `translation`, `background`).
 */
object OrpheonLyrics {
    private const val TAG = "OrpheonLyrics"
    private const val LYRICS_TIMEOUT_MS = 8_000L
    private const val ROMANIZE_TIMEOUT_MS = 8_000L
    private const val MAX_LINES = 3_000

    /** True when an enabled extension provides lyrics. */
    @JvmStatic
    fun hasProvider(): Boolean = OrpheonRuntime.mainEngines().any { it.pkg.manifest.hasAction("lyrics.provide") }

    /** True when an enabled extension romanizes lyrics. */
    @JvmStatic
    fun hasRomanizer(): Boolean = OrpheonRuntime.mainEngines().any { it.pkg.manifest.hasAction("lyrics.romanize") }

    /** The track object a lyrics hook receives. */
    fun track(spotifyId: String?, title: String?, artist: String?, album: String?, durationMs: Long): Map<String, Any?> {
        val id = spotifyId?.trim().orEmpty()
        val artists = artist.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return linkedMapOf(
            "id" to id.ifEmpty { title.orEmpty() },
            "uri" to (if (id.isNotEmpty()) "spotify:track:$id" else null),
            "title" to title.orEmpty(),
            "artist" to (artists.firstOrNull() ?: artist.orEmpty()),
            "artists" to artists,
            "album" to album.orEmpty(),
            "durationMs" to durationMs.coerceAtLeast(0L),
            "isrc" to null,
            "cover" to null,
            "quality" to "cd",
            "ahead" to false,
        )
    }

    /**
     * Asks the lyrics extensions in install order and returns the first usable answer as lyrics
     * JSON, or null. Runs on the calling thread; each extension has [LYRICS_TIMEOUT_MS].
     */
    @JvmStatic
    fun fetch(spotifyId: String?, title: String?, artist: String?, album: String?, durationMs: Long): JSONObject? {
        if (title.isNullOrBlank()) return null
        val argument = track(spotifyId, title, artist, album, durationMs)
        for (engine in OrpheonRuntime.mainEngines()) {
            if (!engine.pkg.manifest.hasAction("lyrics.provide")) continue
            val answer = engine.callHookValue("lyrics", argument, LYRICS_TIMEOUT_MS) ?: continue
            val data = runCatching { convert(answer, engine.pkg.manifest.name) }
                .onFailure { Log.w(TAG, "${engine.pkg.manifest.id}: lyrics answer not read: ${it.message}") }
                .getOrNull() ?: continue
            Log.i(TAG, "${engine.pkg.manifest.id}: ${data.optString("mode")} lyrics, ${data.optJSONArray("lines")?.length()} lines")
            return data.put(LyricsSwitches.EXTENSION, OrpheonRuntime.PROVIDER_PREFIX + engine.pkg.manifest.id)
        }
        return null
    }

    /** Converts one `lyrics` answer to Spotishit lyrics JSON; null when it holds no lines. */
    fun convert(answer: Any?, extensionName: String): JSONObject? {
        val map = answer as? Map<*, *> ?: return null
        val provider = (map["provider"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(60)
        val label = if (provider != null && provider != extensionName) "$provider · $extensionName" else extensionName
        val plain = map["plain"] as? String
        val rawLines = (map["lines"] as? List<*>).orEmpty().take(MAX_LINES)
        if (rawLines.isEmpty()) {
            if (plain.isNullOrBlank()) return null
            val lines = JSONArray()
            for (text in plain.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_LINES)) {
                lines.put(staticLine(text))
            }
            if (lines.length() == 0) return null
            return result("Static", label, lines, null)
        }
        val synced = map["synced"] as? Boolean ?: true
        data class Raw(val start: Long, val end: Long, val text: String, val words: List<Triple<String, Long, Long>>, val translation: String?, val roman: String?, val opposite: Boolean, val background: Boolean)
        val parsed = ArrayList<Raw>()
        for (entry in rawLines) {
            val line = entry as? Map<*, *> ?: continue
            val words = (line["words"] as? List<*>).orEmpty().mapNotNull { w ->
                val word = w as? Map<*, *> ?: return@mapNotNull null
                val text = word["text"] as? String ?: return@mapNotNull null
                val start = (word["time"] as? Number)?.toLong() ?: return@mapNotNull null
                Triple(text, start, (word["end"] as? Number)?.toLong() ?: -1L)
            }
            val text = (line["text"] as? String)?.takeIf { it.isNotBlank() } ?: words.joinToString("") { it.first }
            if (text.isBlank()) continue
            val start = (line["time"] as? Number)?.toLong() ?: words.firstOrNull()?.second ?: -1L
            val end = (line["end"] as? Number)?.toLong() ?: -1L
            val voice = (line["voice"] as? String)?.lowercase()
            parsed += Raw(
                start = start,
                end = end,
                text = text,
                words = words,
                translation = (line["translation"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                roman = (line["romanization"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                opposite = voice == "v2" || voice == "2" || voice == "right",
                background = line["background"] == true,
            )
        }
        if (parsed.isEmpty()) return null
        val timed = synced && parsed.any { it.start >= 0 }
        val anyWords = timed && parsed.any { it.words.isNotEmpty() }
        val mode = when {
            !timed -> "Static"
            anyWords -> "Syllable"
            else -> "Line"
        }
        val lines = JSONArray()
        var lastLead: JSONObject? = null
        val sorted = if (timed) parsed.sortedBy { it.start } else parsed
        for ((index, raw) in sorted.withIndex()) {
            val json = if (!timed) {
                staticLine(raw.text.trim())
            } else {
                val nextStart = sorted.drop(index + 1).firstOrNull { !it.background }?.start ?: -1L
                val end = when {
                    raw.end > raw.start -> raw.end
                    raw.words.isNotEmpty() && raw.words.last().third > raw.start -> raw.words.last().third
                    nextStart > raw.start -> nextStart
                    else -> raw.start + 5_000L
                }
                timedLine(raw.text, raw.start.coerceAtLeast(0L), end, if (anyWords) raw.words else emptyList())
            }
            raw.translation?.let { json.put("translation", it) }
            if (raw.roman != null && (mode != "Syllable" || raw.words.isEmpty())) json.put("roman", raw.roman)
            json.put("opposite", raw.opposite)
            val lead = lastLead
            if (raw.background && timed && lead != null) {
                val background = lead.optJSONArray("background") ?: JSONArray().also { lead.put("background", it) }
                background.put(json)
                continue
            }
            lines.put(json)
            lastLead = json
        }
        if (lines.length() == 0) return null
        val language = (map["translationLanguage"] as? String)?.takeIf { it.isNotBlank() }
        return result(mode, label, lines, language)
    }

    private fun result(mode: String, label: String, lines: JSONArray, translationLanguage: String?): JSONObject {
        val data = JSONObject()
            .put("mode", mode)
            .put("source", label)
            .put("provider", label)
            .put("exactMatch", true)
            .put("lines", lines)
        if (translationLanguage != null) data.put("translationLang", translationLanguage)
        return data
    }

    private fun staticLine(text: String): JSONObject = JSONObject()
        .put("text", text)
        .put("roman", text)
        .put("start", -1)
        .put("end", -1)
        .put("words", JSONArray())

    /** A timed line; word texts are joined as the TTML reader joins them, with character ranges. */
    private fun timedLine(text: String, start: Long, end: Long, words: List<Triple<String, Long, Long>>): JSONObject {
        if (words.isEmpty()) {
            val clean = text.trim()
            return JSONObject().put("text", clean).put("roman", clean).put("start", start).put("end", end).put("words", JSONArray())
        }
        val built = StringBuilder()
        val ranges = JSONArray()
        var space = false
        for ((index, word) in words.withIndex()) {
            val value = word.first
            if (value.isBlank()) {
                if (value.isNotEmpty() && built.isNotEmpty()) space = true
                continue
            }
            if ((space || value.first().isWhitespace()) && built.isNotEmpty()) built.append(' ')
            val from = built.length
            built.append(value.trim())
            val to = built.length
            val wordEnd = when {
                word.third > word.second -> word.third
                index + 1 < words.size -> words[index + 1].second.coerceAtLeast(word.second)
                else -> end.coerceAtLeast(word.second)
            }
            ranges.put(
                JSONObject().put("from", from).put("to", to).put("romanFrom", from).put("romanTo", to)
                    .put("start", word.second).put("end", wordEnd),
            )
            space = value.last().isWhitespace()
        }
        val joined = built.toString()
        return JSONObject().put("text", joined).put("roman", joined).put("start", start).put("end", end).put("words", ranges)
    }

    /**
     * Adds the Latin-script reading to the lines of [data] that are in another script, from the
     * first romanizing extension that answers. Returns the changed copy, or null when nothing was
     * added. Lines with word timing keep their word sweep on the original text; their reading is
     * shown as whole lines.
     */
    @JvmStatic
    fun romanize(data: JSONObject?, spotifyId: String?, title: String?, artist: String?, album: String?, durationMs: Long): JSONObject? {
        if (data == null || data.has("romanizedBy")) return null
        val lines = data.optJSONArray("lines") ?: return null
        val wanted = ArrayList<Map<String, Any?>>()
        for (index in 0 until lines.length()) {
            val line = lines.optJSONObject(index) ?: continue
            val text = line.optString("text")
            val roman = line.optString("roman")
            if (needsReading(text) && (roman.isBlank() || roman == text)) wanted += mapOf("index" to index, "text" to text)
        }
        if (wanted.isEmpty()) return null
        val argument = mapOf(
            "track" to track(spotifyId, title, artist, album, durationMs),
            "lines" to wanted,
        )
        for (engine in OrpheonRuntime.mainEngines()) {
            if (!engine.pkg.manifest.hasAction("lyrics.romanize")) continue
            val answer = engine.callHookValue("lyrics-romanize", argument, ROMANIZE_TIMEOUT_MS) as? Map<*, *> ?: continue
            val readings = (answer["lines"] as? List<*>).orEmpty().mapNotNull { entry ->
                val row = entry as? Map<*, *> ?: return@mapNotNull null
                val index = (row["index"] as? Number)?.toInt() ?: return@mapNotNull null
                val reading = (row["romanization"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                index to reading
            }
            if (readings.isEmpty()) continue
            val copy = JSONObject(data.toString())
            val copied = copy.getJSONArray("lines")
            var added = 0
            for ((index, reading) in readings) {
                val line = copied.optJSONObject(index) ?: continue
                line.put("roman", reading)
                // The word ranges point into the original text; with a reading the line is shown whole.
                val words = line.optJSONArray("words")
                if (words != null) {
                    for (w in 0 until words.length()) words.optJSONObject(w)?.put("romanFrom", -1)?.put("romanTo", -1)
                }
                added++
            }
            if (added == 0) continue
            copy.put("romanizedBy", engine.pkg.manifest.name)
            Log.i(TAG, "${engine.pkg.manifest.id}: romanized $added lines")
            return copy
        }
        return null
    }

    /** True for text with letters outside the Latin script. */
    internal fun needsReading(text: String): Boolean = text.any { ch ->
        Character.isLetter(ch) && Character.UnicodeScript.of(ch.code) != Character.UnicodeScript.LATIN
    }
}
