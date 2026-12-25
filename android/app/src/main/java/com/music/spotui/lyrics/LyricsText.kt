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

package com.music.spotui.lyrics

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Reads lyrics files, which come from many programs and in many text encodings. */
object LyricsText {
    private val OFFSET = Regex("(?im)^\\s*\\[offset:\\s*([+-]?\\d{1,6})\\s*]")

    /**
     * The text of a lyrics file: by its byte order mark, else as UTF-8, else in the encoding that
     * programs without Unicode use for the language of [locale].
     */
    @JvmStatic
    @JvmOverloads
    fun decode(bytes: ByteArray, locale: Locale = Locale.getDefault()): String {
        fun marked(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
        return when {
            marked(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            marked(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            marked(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> strict(bytes, Charsets.UTF_8) ?: String(bytes, older(locale))
        }
    }

    /**
     * How many milliseconds earlier than their timestamps the lines of [lrc] are meant to appear,
     * from its `[offset:...]` tag; 0 without one.
     */
    @JvmStatic
    fun offsetMs(lrc: String): Long = OFFSET.find(lrc)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private fun strict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private fun older(locale: Locale): Charset {
        val name = when (locale.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "Big5" else "GB18030"
            "ja" -> "Shift_JIS"
            "ko" -> "EUC-KR"
            "ru", "uk", "be", "bg" -> "windows-1251"
            "pl", "cs", "sk", "hu", "hr", "sl", "ro" -> "windows-1250"
            "el" -> "windows-1253"
            "tr" -> "windows-1254"
            "ar", "fa" -> "windows-1256"
            "th" -> "windows-874"
            "vi" -> "windows-1258"
            else -> "windows-1252"
        }
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.ISO_8859_1)
    }
}
