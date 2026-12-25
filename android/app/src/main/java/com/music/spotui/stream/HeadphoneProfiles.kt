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
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import org.tukaani.xz.XZInputStream

/**
 * Corrections for headphones as values of the ten-band equalizer, from the AutoEq project (MIT,
 * see NOTICE.md). `tools/autoeq/pack_headphones.py` writes the file and describes its format.
 *
 * The list is read when the Headphones page opens and released with it. A chosen correction is
 * saved with its values, so playback never reads this file.
 */
class HeadphoneProfiles private constructor(private val names: List<String>, private val values: ByteArray) {
    /** The names without spaces, punctuation and accents, for searching. */
    private val plain = names.map(::plain)

    val size get() = names.size

    fun name(index: Int): String = names[index]

    /** The gains of the ten bands in dB. */
    fun bands(index: Int) = FloatArray(BANDS) { band -> (values[band * size + index] - FLAT) / 2f }

    /** The overall level in dB, which makes room for the raised bands. */
    fun level(index: Int): Float = -values[BANDS * size + index] / 2f

    /**
     * The headphones whose names have every word of [query], at most [limit]: first the names that
     * begin with it, then those that have it in one piece. An empty query gives the first names.
     */
    fun search(query: String, limit: Int): List<Int> {
        val words = query.split(' ', '-', '/', '_').map(::plain).filter { it.isNotEmpty() }
        val whole = words.joinToString("")
        return names.indices.filter { index -> words.all { it in plain[index] } }
            .sortedBy { index -> if (plain[index].startsWith(whole)) 0 else if (whole in plain[index]) 1 else 2 }
            .take(limit)
    }

    /**
     * The headphones that the name of a connected device speaks of: "WH-1000XM4" or "Anna's
     * WH-1000XM4" for the Sony WH-1000XM4. Names of a few letters are left out, because they are
     * part of other words.
     */
    fun forDevice(device: String, limit: Int): List<Int> {
        val shown = plain(device)
        if (shown.length < SHORTEST_NAME) return emptyList()
        return names.indices.filter { index ->
            val model = plain(names[index].substringAfter(' ').substringBefore(" ("))
            shown in plain[index] || model.length >= SHORTEST_NAME && model in shown
        }.sortedBy { index -> if (plain[index].endsWith(shown)) 0 else 1 }.take(limit)
    }

    companion object {
        private const val ASSET = "headphones.xz"
        private const val BANDS = 10

        /** The byte of a band that is neither raised nor lowered. */
        private const val FLAT = 24
        private const val SHORTEST_NAME = 5

        /** Reads the list from the app's files; takes a few hundredths of a second. */
        fun load(context: Context): HeadphoneProfiles = context.assets.open(ASSET).use(::read)

        internal fun read(packed: InputStream): HeadphoneProfiles {
            val data = XZInputStream(packed).use { it.readBytes() }
            val count = (data[0].toInt() and 0xff shl 8) or (data[1].toInt() and 0xff)
            val names = 2 + count * (BANDS + 1)
            return HeadphoneProfiles(String(data, names, data.size - names, Charsets.UTF_8).split('\n'), data.copyOfRange(2, names))
                .also { check(it.size == count) }
        }

        /** [text] in lower case with nothing but letters and digits, and letters without accents. */
        private fun plain(text: String): String = buildString(text.length) {
            for (letter in if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFD)) {
                if (letter.isLetterOrDigit()) append(letter)
            }
        }.lowercase(Locale.ROOT)
    }
}
