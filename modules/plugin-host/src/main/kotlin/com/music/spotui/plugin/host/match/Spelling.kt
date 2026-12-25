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
package com.music.spotui.plugin.host.match

import android.annotation.SuppressLint
import android.icu.text.Transliterator
import java.text.Normalizer

/**
 * Compares names and titles that are written in different scripts, or in Latin letters in
 * different ways: "عمرو جابر", "Amr Gaber" and "Amro Jaber" are one name.
 *
 * Both texts are written in Latin letters and reduced to their consonants, because the vowels are
 * what transcriptions differ in most, and Arabic and Hebrew hardly write them. Consonants that
 * transcriptions exchange, such as "k", "q" and "g", count as one. That leaves out much of a text,
 * so an agreement is evidence only next to another one, such as an equal length.
 *
 * The extensions that need this comparison contain this same file under their own package.
 */
object Spelling {

    /** The share of consonants that must agree. Texts with up to four must agree in all of them. */
    private const val SAME = 0.8

    /**
     * The system's transliterator, or null where it is missing, as in plain unit tests. It became
     * part of the public functions with Android 10; earlier versions contain the same class.
     */
    @get:SuppressLint("NewApi")
    private val toLatin: Transliterator? by lazy { runCatching { Transliterator.getInstance("Any-Latin") }.getOrNull() }

    private val SPACES = Regex("\\s+")
    private val DOUBLED = Regex("([a-z])\\1+")

    /** The two Arabic letters that are written with a plain "h", as in "ṣḥby" for "صحبي". */
    private val OWN_H = Regex("[hḥ]")

    /** Digits that stand for Arabic letters in Latin text, as in "7abibi" and "Sare2li". */
    private val CHAT_DIGIT = Regex("[235789](?=[a-z])")

    /** Consonants and the class each counts as, longest first. All others, and the vowels, are left out. */
    private val CLASSES = listOf(
        "sch" to "S", "ch" to "S", "sh" to "S", "zh" to "S", "kh" to "K", "gh" to "K", "ck" to "K", "th" to "T", "dh" to "D", "ph" to "F",
        "b" to "B", "p" to "B", "c" to "K", "d" to "D", "f" to "F", "g" to "K", "h" to "H", "j" to "K", "k" to "K", "l" to "L", "m" to "M",
        "n" to "N", "q" to "K", "r" to "R", "s" to "S", "t" to "T", "v" to "F", "x" to "KS", "z" to "S",
    )

    /**
     * True when [first] and [second] can be two spellings of one name or title. A text that gives
     * both spellings, as in "عصام صاصا - Essam Sasa", may agree in either of them.
     */
    fun alike(first: String, second: String): Boolean =
        forms(first).any { a -> forms(second).any { b -> soundAlike(consonants(a), consonants(b)) } }

    /**
     * True when the title [found] is [wanted] in another spelling or script. Both must mark the
     * same version and language; a suffix that names neither, such as a film or a guest, may differ.
     */
    fun isSameTitle(wanted: String, found: String): Boolean =
        VersionWords.of(wanted) == VersionWords.of(found) &&
            VersionWords.languages(wanted) == VersionWords.languages(found) &&
            alike(VersionWords.mainTitle(wanted), VersionWords.mainTitle(found))

    private fun forms(text: String): List<String> = (listOf(text) + text.split(VersionWords.DASH)).distinct()

    private fun soundAlike(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty() || numbers(a) != numbers(b)) return false
        return 1.0 - distance(a, b).toDouble() / maxOf(a.length, b.length) >= SAME
    }

    private fun numbers(text: String): String = text.filter { it.isDigit() }

    /** The consonant classes and the numbers of [text], without spaces: "Amr Gaber" is "MRKBR". */
    private fun consonants(text: String): String =
        text.trim().split(SPACES).joinToString("") { word -> VersionWords.fold(latin(word)).split(" ").joinToString("", transform = ::classes) }

    private fun classes(word: String): String {
        val letters = word.replace(CHAT_DIGIT, "").replace(DOUBLED, "$1").removeSuffix("h")
        return buildString {
            var at = 0
            while (at < letters.length) {
                val found = CLASSES.firstOrNull { letters.startsWith(it.first, at) }
                if (found != null) append(found.second) else if (letters[at].isDigit()) append(letters[at])
                at += found?.first?.length ?: 1
            }
        }
    }

    /** [word] in Latin letters, with the system's scholarly letters replaced by the usual ones. */
    private fun latin(word: String): String {
        val script = word.firstOrNull { it.isLetter() }?.let { Character.UnicodeScript.of(it.code) }
        if (script == null || script == Character.UnicodeScript.LATIN) return word
        val written = toLatin?.transliterate(word)?.lowercase() ?: return word
        val letters = when (script) {
            Character.UnicodeScript.CYRILLIC -> written.replace("h", "kh").replace("j", "y")
            // An "h" that belongs to the consonant before it is marked there ("ẖ"); a plain one is a letter of its own.
            Character.UnicodeScript.ARABIC -> Normalizer.normalize(written, Normalizer.Form.NFC).replace(OWN_H, " h")
            else -> written
        }
        return letters.replace("ẗ", "").replace("š", "sh").replace("ž", "zh").replace("č", "ch").replace("c", "ch").replace("chh", "ch")
    }

    /** The number of single changes that turn [a] into [b]. */
    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }
}
