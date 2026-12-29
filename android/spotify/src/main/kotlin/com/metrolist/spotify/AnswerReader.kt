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

package com.metrolist.spotify

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/**
 * Reads the JSON answer of a catalog query. The result is the tree that `Json.parseToJsonElement`
 * makes of the same text, without the fields named in [UNUSED].
 *
 * One hundred rows of a playlist arrive as 420 KB of JSON, two thirds of it in fields that the app
 * does not read. As text and as a complete tree one such answer takes 5 MB of memory, and a long
 * playlist consists of a hundred of them. This reader works on the received bytes: it passes over
 * the unused fields without creating anything, and it creates each field name once per answer.
 */
internal class AnswerReader private constructor(private val bytes: ByteArray) {
    private var at = 0
    private val names = arrayOfNulls<String>(NAMES)

    private fun value(): JsonElement = when (next()) {
        '{' -> members()
        '[' -> elements()
        '"' -> JsonPrimitive(text())
        else -> literal()
    }

    private fun members(): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>()
        list('}') {
            val name = name()
            take(':')
            if (name in UNUSED) skip() else fields[name] = value()
        }
        return JsonObject(fields)
    }

    private fun elements(): JsonArray {
        val values = ArrayList<JsonElement>()
        list(']') { values += value() }
        return JsonArray(values)
    }

    /** Reads the entries between the bracket at the current place and [end]. */
    private inline fun list(end: Char, entry: () -> Unit) {
        at++
        if (next() == end) {
            at++
            return
        }
        while (true) {
            entry()
            if (next() == end) {
                at++
                return
            }
            take(',')
        }
    }

    /** The sign at the current place, after any white space. Signs outside ASCII do not matter here. */
    private fun next(): Char {
        while (bytes[at] in 0..' '.code) at++
        return bytes[at].toInt().toChar()
    }

    private fun take(sign: Char) {
        if (next() != sign) throw malformed()
        at++
    }

    /** The name of a field. Names repeat in every row, so one read before is used again. */
    private fun name(): String {
        if (next() != '"') throw malformed()
        val start = at + 1
        var end = start
        var hash = 0
        while (bytes[end] != QUOTE) {
            if (bytes[end] == BACKSLASH) return text()
            hash = hash * 31 + bytes[end++]
        }
        at = end + 1
        val place = (hash xor (hash ushr 8)) and (NAMES - 1)
        names[place]?.let { if (it.isAt(start, end)) return it }
        return String(bytes, start, end - start).also { names[place] = it }
    }

    private fun String.isAt(start: Int, end: Int): Boolean =
        length == end - start && indices.all { this[it].code == bytes[start + it].toInt() }

    /** The text between the quotation mark at the current place and the closing one. */
    private fun text(): String {
        var start = ++at
        while (bytes[at] != QUOTE && bytes[at] != BACKSLASH) at++
        if (bytes[at] == QUOTE) return String(bytes, start, at++ - start)
        return buildString {
            while (true) {
                append(String(bytes, start, at - start))
                if (bytes[at] == QUOTE) break
                append(escaped())
                start = at
                while (bytes[at] != QUOTE && bytes[at] != BACKSLASH) at++
            }
            at++
        }
    }

    /** The sign that the escape sequence at the current place stands for. */
    private fun escaped(): Char {
        at += 2
        return when (val sign = bytes[at - 1].toInt().toChar()) {
            '"', '\\', '/' -> sign
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                at += 4
                String(bytes, at - 4, 4).toIntOrNull(16)?.toChar() ?: throw malformed()
            }
            else -> throw malformed()
        }
    }

    /** A number, `true`, `false` or `null`. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun literal(): JsonPrimitive {
        val start = at
        while (at < bytes.size && (bytes[at].toInt().toChar().isLetterOrDigit() || bytes[at].toInt().toChar() in "+-.")) at++
        return when (val word = String(bytes, start, at - start)) {
            "null" -> JsonNull
            "" -> throw malformed()
            else -> try {
                JsonUnquotedLiteral(word)
            } catch (_: IllegalArgumentException) {
                throw malformed()
            }
        }
    }

    /** Passes over the value at the current place. */
    private fun skip() {
        var open = 0
        do {
            when (next()) {
                '{', '[' -> { open++; at++ }
                '}', ']' -> { open--; at++ }
                ',', ':' -> at++
                '"' -> {
                    at++
                    while (bytes[at] != QUOTE) at += if (bytes[at] == BACKSLASH) 2 else 1
                    at++
                }
                else -> literal()
            }
        } while (open > 0)
    }

    private fun malformed() = SerializationException("Malformed answer at byte $at of ${bytes.size}")

    companion object {
        /**
         * Large fields of catalog answers that no code reads. `AnswerReaderTest` fails when one of
         * them is named anywhere else in the sources.
         */
        val UNUSED = setOf(
            "itemV3", "associationsV3", "squareCoverImage", "videoPreviewThumbnail", "relatedMusicVideos", "sharingInfo",
        )

        private const val NAMES = 256
        private const val QUOTE = '"'.code.toByte()
        private const val BACKSLASH = '\\'.code.toByte()

        /** The tree of [answer], a complete JSON text in UTF-8, or a [SerializationException]. */
        fun read(answer: ByteArray): JsonElement = with(AnswerReader(answer)) {
            try {
                value().also {
                    while (at < answer.size) if (answer[at++] !in 0..' '.code) throw malformed()
                }
            } catch (_: IndexOutOfBoundsException) {
                throw SerializationException("The answer ends too early, after ${answer.size} bytes")
            }
        }
    }
}
