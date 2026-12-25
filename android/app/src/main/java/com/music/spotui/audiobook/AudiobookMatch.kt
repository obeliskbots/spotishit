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
package com.music.spotui.audiobook

import java.text.Normalizer
import java.util.Locale

/**
 * Decides whether a public-domain recording is the same book as a catalog audiobook.
 *
 * Titles are compared by their core words: accents folded, brackets, subtitles and alternative
 * titles ("Frankenstein; or, The Modern Prometheus") removed, a leading article dropped and
 * edition words at the end ("Unabridged", "Annotated") ignored. Authors are compared by the
 * recording's author surnames, which must appear in the catalog author names. A recording in
 * the listener's language is preferred, then English; recordings in other languages are not
 * offered. Among equal matches a solo reading is preferred to a dramatic reading, then the
 * newer recording, which usually has the cleaner sound.
 */
internal object AudiobookMatch {
    /** Words at the end of a catalog title that describe the edition, not the book. */
    private val editionWords = setOf(
        "unabridged", "abridged", "annotated", "illustrated", "classic", "classics", "edition",
        "complete", "original", "version", "audiobook", "novel", "dramatized", "dramatised", "english",
    )
    private val articles = setOf("the", "a", "an")
    private val brackets = Regex("""[(\[{][^)\]}]*[)\]}]""")
    private val subtitle = Regex(""":|;| - | – | — |,\s*or\b|\bor,""")
    private val accents = Regex("""\p{M}+""")
    private val nonWord = Regex("""[^\p{L}\p{N} ]+""")
    private val dramatic = Regex("""(?i)dramati[sz]ed|dramatic""")

    /** [text] in lower case with accents removed. */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(accents, "")
            .lowercase(Locale.ROOT)

    /** The core words of a book title (see the class description). */
    fun core(title: String): List<String> = words(title, keepSubtitle = false)

    /** The words of a book title like [core], with its subtitle kept. */
    fun full(title: String): List<String> = words(title, keepSubtitle = true)

    private fun words(title: String, keepSubtitle: Boolean): List<String> {
        val folded = fold(title).replace(brackets, " ")
        val main = if (keepSubtitle) folded else folded.split(subtitle).firstOrNull().orEmpty()
        val words = main.replace("&", " and ").replace("'", "").replace("’", "")
            .replace(nonWord, " ")
            .split(' ')
            .filter { it.isNotBlank() }
            .toMutableList()
        while (words.size > 1 && words.first() in articles) words.removeAt(0)
        while (words.size > 1 && words.last() in editionWords) words.removeAt(words.size - 1)
        return words
    }

    /**
     * How closely two titles agree: 1 for the same core words, 0.7 when at least four in five of
     * their distinct words are shared, else 0. A title that only starts like another ("Pride and
     * Prejudice and Zombies") is a different book.
     */
    fun titleScore(a: String, b: String): Double {
        val x = core(a)
        val y = core(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        val union = (x + y).toSet().size
        val shared = x.toSet().intersect(y.toSet()).size
        return if (union > 0 && shared * 10 >= union * 8) 0.7 else 0.0
    }

    /**
     * Whether one of [surnames] (the recording's authors) appears in [authors] (the catalog's
     * author names). Null when the catalog names no author.
     */
    fun authorMatches(authors: List<String>, surnames: List<String>): Boolean? {
        val words = authors.flatMap { nameWords(it) }.toSet()
        if (words.isEmpty()) return null
        return surnames.any { surname ->
            val parts = nameWords(surname)
            parts.isNotEmpty() && parts.last() in words
        }
    }

    private fun nameWords(text: String): List<String> =
        fold(text).replace("'", "").replace(nonWord, " ").split(' ').filter { it.length > 1 }

    /** Every word of a name, initials included ("h", "g", "wells" for "H. G. Wells"). */
    private fun nameTokens(text: String): List<String> =
        fold(text).replace("'", "").replace(nonWord, " ").split(' ').filter { it.isNotBlank() }

    /**
     * The words of a name in Latin script. LibriVox adds a name in its original script to some
     * authors ("Sun Tzu 孙武"); those words are left out when the name also has Latin words.
     */
    private fun latinWords(text: String): List<String> =
        nameWords(text).let { words -> words.filter { word -> word.all { it in 'a'..'z' || it in '0'..'9' } }.ifEmpty { words } }

    /**
     * Whether one of a recording's [recording] authors is one of the catalog's [authors]. Every
     * word of the recording author's surname must appear in a catalog name, and a first name, when
     * the recording gives one, must agree with that catalog name by a word or an initial, so
     * "Lao Tzu" is not taken for "Sun Tzu". Null when the catalog names no author.
     */
    fun recordingAuthorMatches(authors: List<String>, recording: List<LibriVoxAuthor>): Boolean? {
        if (authors.all { nameWords(it).isEmpty() }) return null
        return recording.any { author ->
            val surname = latinWords(author.surname)
            if (surname.isEmpty()) return@any false
            authors.any { name ->
                val words = nameWords(name)
                if (!words.containsAll(surname)) return@any false
                val given = latinWords(author.first)
                val initials = nameTokens(name).filter { it !in surname }.map { it.first() }
                // A catalog name that is only the surname ("Homer", "Dickens") cannot disagree.
                if (given.isEmpty() || initials.isEmpty()) return@any true
                given.any { it in words || it.first() in initials }
            }
        }
    }

    /** Whether a recording's title marks it as a dramatic (multi-voice) reading. */
    fun isDramatic(title: String): Boolean = dramatic.containsMatchIn(title)

    /**
     * The LibriVox language name for an app language tag such as "en", "de" or "pt-BR". Unknown
     * languages fall back to English.
     */
    fun languageName(tag: String): String = when (tag.substringBefore('-').lowercase(Locale.ROOT)) {
        "de" -> "German"
        "fr" -> "French"
        "es" -> "Spanish"
        "it" -> "Italian"
        "nl" -> "Dutch"
        "pt" -> "Portuguese"
        "pl" -> "Polish"
        "ru" -> "Russian"
        "uk" -> "Ukrainian"
        "sv" -> "Swedish"
        "ja" -> "Japanese"
        "zh" -> "Chinese"
        "fi" -> "Finnish"
        "tr" -> "Turkish"
        else -> "English"
    }

    /**
     * The recordings of [candidates] that are the book [title] by [authors], best first. Only
     * complete recordings in [language] or English are returned. When the catalog names no
     * author, only an exact title match is accepted.
     */
    fun rank(
        title: String,
        authors: List<String>,
        candidates: List<LibriVoxBook>,
        language: String,
    ): List<LibriVoxBook> {
        data class Scored(val book: LibriVoxBook, val score: Double)
        return candidates.mapNotNull { book ->
            if (book.totalSeconds <= 0L) return@mapNotNull null
            if (!book.language.equals(language, true) && !book.language.equals("English", true)) return@mapNotNull null
            val titleScore = titleScore(title, book.title)
            if (titleScore < 0.7) return@mapNotNull null
            val author = recordingAuthorMatches(authors, book.authors)
            if (author == false) return@mapNotNull null
            if (author == null && titleScore < 1.0) return@mapNotNull null
            var score = titleScore * 10
            // The same subtitle too: "Pride and Prejudice" before "Pride and Prejudice: A Play".
            if (full(title) == full(book.title)) score += 1
            if (author == true) score += 3
            if (book.language.equals(language, true)) score += 2
            if (isDramatic(book.title)) score -= 1.5
            Scored(book, score)
        }.sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.book.id.toLongOrNull() ?: 0L })
            .map { it.book }
    }

    /**
     * The words used to search the LibriVox catalog for [title]: its first core words, which the
     * catalog matches at the start of its own titles (it stores titles without a leading article).
     */
    fun searchPrefix(title: String): String = core(title).take(4).joinToString(" ")

    /** A catalog title that marks a repeat upload of a text, such as "(Version 2)" or "(Dramatic Reading)". */
    private val repeatUpload = Regex("""(?i)\(\s*(version\b|dramati|librivox)""")

    /**
     * How well a catalog edition named [name] suits a free-row entry for [title]: the exact title
     * comes first, then the same words, and repeat uploads marked "(Version 2)" or "(Dramatic
     * Reading)" come last.
     */
    fun editionScore(name: String, title: String): Int {
        val exact = when {
            fold(name.trim()) == fold(title.trim()) -> 2
            full(name) == full(title) -> 1
            else -> 0
        }
        return exact - if (repeatUpload.containsMatchIn(name)) 3 else 0
    }

    /** Credit lines that catalog descriptions repeat at the top ("Author(s): ...", "Narrator(s): ..."). */
    private val creditLine = Regex(
        "^(authors?|author\\(s\\)|narrators?|narrator\\(s\\)|narrated by|read by|written by|translators?|translated by)\\s*:.*$",
        RegexOption.IGNORE_CASE,
    )

    /** A first line that only names the reader ("Read by Dan Stevens"), with no sentence after it. */
    private val readerLine = Regex("^(read|narrated|performed) by [^.!?:]{1,60}$", RegexOption.IGNORE_CASE)

    /**
     * The description shown under "About this book". The page shows the author and the reader
     * itself, so credit lines at the top of a catalog description are left out. A catalog's
     * narrator also names a different recording from the one that plays. Some descriptions run
     * "Read by [readers]" straight into the first sentence ("Read by Dan StevensThe most …");
     * that lead-in is removed when it names one of [readers] exactly.
     */
    fun aboutText(description: String, readers: List<String> = emptyList()): String {
        val lines = description.replace("\r\n", "\n").lines()
        var start = 0
        while (start < lines.size && lines[start].trim().let { it.isBlank() || creditLine.matches(it) || readerLine.matches(it) }) start++
        val rest = lines.drop(start).toMutableList()
        val first = rest.firstOrNull()?.trim() ?: return ""
        val lead = readers.filter { it.isNotBlank() }.flatMap { name ->
            listOf("Read by ", "Narrated by ", "Performed by ").map { it + name.trim() }
        }.firstOrNull { first.startsWith(it, ignoreCase = true) }
        if (lead != null) rest[0] = first.substring(lead.length).trimStart(' ', '.', ',', ';', ':', '-', '–', '—')
        return rest.joinToString("\n").trim()
    }
}
