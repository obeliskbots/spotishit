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
package com.music.spotui.library

import java.text.Normalizer
import java.util.Locale

/**
 * What a listener typed into the find field of a list. Upper case, accents and spaces around the
 * text make no difference, so "beyonce " finds "Beyoncé" as the search page does.
 */
internal class FindText(query: String) {
    private val typed = query.trim()
    private val folded = fold(typed)

    /** Whether the whole text stands in one of [texts]. An empty text stands in all of them. */
    fun isIn(vararg texts: String): Boolean =
        typed.isEmpty() || texts.any { it.contains(typed, ignoreCase = true) || folded in fold(it) }

    /** Whether each word stands somewhere in [text]. */
    fun wordsIn(text: String): Boolean {
        val words = folded.split(SPACES).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val within = fold(text)
        return words.all { it in within }
    }

    companion object {
        /** The accents of Latin, Greek and Cyrillic letters. The vowel signs of Hindi or Thai belong to the word. */
        private val ACCENTS = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val SPACES = Regex("\\s+")

        /** [text] in lower case without accents, for comparing. */
        fun fold(text: String): String {
            val lower = text.lowercase(Locale.ROOT)
            // Most titles have only plain letters, which spares a long list the slower steps.
            if (lower.all { it.code < 0x80 }) return lower
            return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(ACCENTS, "")
        }
    }
}
