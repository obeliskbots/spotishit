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
package com.music.spotui.meaning

import java.text.Normalizer
import java.util.Locale

/** One song from a Genius search. */
data class GeniusHit(
    val id: Long,
    val title: String,
    val artist: String,
    val path: String,
    val url: String,
    val art: String,
)

/** One explained part of the lyrics: the quoted [fragment] and the community's [body]. */
data class GeniusNote(
    val fragment: String,
    val body: String,
    val accepted: Boolean,
    val verified: Boolean,
    val votes: Int,
)

/**
 * Matching rules for Genius results: which search hit is the playing song, and in which order the
 * explained lines are shown. Pure functions, so they can be tested without a network.
 *
 * The approach (several search phrasings, title and artist scoring, skipping translation pages)
 * follows BitChord's Genius lookup (`shared/.../data/lyrics/Genius.kt`); the code is written for
 * Spotishit.
 */
object GeniusMatch {

    private val BRACKETS = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val DASH_SUFFIX = Regex("\\s+[-–—]\\s+.*$")
    private val NON_WORD = Regex("[^\\p{L}\\p{Nd}]+")
    private val MARKS = Regex("\\p{M}+")
    private val VERSION_WORDS = listOf("remix", "live", "acoustic", "instrumental", "demo", "cover", "sped up", "slowed", "nightcore")

    /** Lower case, accents removed, "&" read as "and", every other symbol a single space. */
    fun normalize(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "")
        return plain.lowercase(Locale.ROOT).replace("&", " and ").replace(NON_WORD, " ").trim()
    }

    /** The title without bracketed parts and without a " - Remastered 2011" style suffix. */
    fun baseTitle(title: String): String {
        val cut = title.replace(BRACKETS, "").replace(DASH_SUFFIX, "").trim()
        return cut.ifEmpty { title.trim() }
    }

    /** The first artist of a "A, B & C" or "A feat. B" credit. */
    fun leadArtist(artist: String): String =
        artist.split(",", " feat. ", " ft. ", " featuring ", " x ", " & ", ";").first().trim()

    /** Search phrasings to try, most specific first, without repeats. */
    fun queries(title: String, artist: String): List<String> {
        val base = baseTitle(title)
        val lead = leadArtist(artist)
        return listOf("$lead $base", "$lead $title", base)
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /** True for Genius's translation and romanization pages, which carry their own artist names. */
    fun isTranslationPage(hit: GeniusHit): Boolean {
        val artist = normalize(hit.artist)
        val path = hit.path.lowercase(Locale.ROOT)
        return artist.startsWith("genius ") || path.contains("translation") || path.contains("romanized") ||
            path.contains("-ceviri") || path.contains("tlumaczenie") || path.contains("traduccion") || path.contains("traducao")
    }

    /**
     * How well [hit] matches the song, or 0 when it is not the song. The title must match (exactly
     * or as a prefix after removing version words), and so must the artist when one is known.
     */
    fun score(hit: GeniusHit, title: String, artist: String): Int {
        if (isTranslationPage(hit)) return 0
        val want = normalize(baseTitle(title))
        val got = normalize(baseTitle(hit.title))
        if (want.isEmpty() || got.isEmpty()) return 0
        var score = when {
            want == got -> 60
            got.startsWith("$want ") || want.startsWith("$got ") -> 30
            else -> return 0
        }
        val wantArtist = normalize(leadArtist(artist))
        if (wantArtist.isNotEmpty()) {
            val credits = normalize(hit.artist)
            score += when {
                credits == wantArtist -> 40
                (" $credits ").contains(" $wantArtist ") || (" $wantArtist ").contains(" $credits ") -> 25
                else -> return 0
            }
        }
        val wantFull = normalize(title)
        val gotFull = normalize(hit.title)
        for (word in VERSION_WORDS) {
            if (gotFull.contains(word) && !wantFull.contains(word)) score -= 20
        }
        return score.coerceAtLeast(0)
    }

    /** The best hit for the song, or null when none matches. */
    fun best(hits: List<GeniusHit>, title: String, artist: String): GeniusHit? =
        hits.map { it to score(it, title, artist) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first

    /**
     * The index of the first lyric line that [fragment] covers, or -1. A fragment matches a line
     * when the line contains the fragment's first line, or the fragment contains the line.
     */
    fun lineIndex(fragment: String, lines: List<String>): Int {
        val first = normalize(fragment.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty())
        if (first.isEmpty() || first.startsWith("verse") && fragment.trim().startsWith("[")) return -1
        val all = normalize(fragment)
        lines.forEachIndexed { index, line ->
            val text = normalize(line)
            if (text.isEmpty()) return@forEachIndexed
            if (text.contains(first) || (text.length >= 8 && all.contains(text))) return index
        }
        return -1
    }

    /**
     * The notes in reading order: notes found in [lines] by their position in the song, then the
     * rest (section notes such as "[Verse 1]" among them) with accepted and verified notes first.
     */
    fun order(notes: List<GeniusNote>, lines: List<String>): List<GeniusNote> {
        val placed = notes.map { it to if (lines.isEmpty()) -1 else lineIndex(it.fragment, lines) }
        val found = placed.filter { it.second >= 0 }.sortedBy { it.second }.map { it.first }
        val rest = placed.filter { it.second < 0 }.map { it.first }
            .sortedWith(compareByDescending<GeniusNote> { it.verified }.thenByDescending { it.accepted })
        return found + rest
    }

    /**
     * Whether [text] is a line such as "Oh" or "No", which stands in many others that have nothing to do with it.
     * Languages that write whole sentences in a few signs, such as Chinese, have no such lines.
     */
    private fun isShort(text: String): Boolean = text.length < 6 && text.all { it < '԰' }

    /** The notes that explain [line], best first. */
    fun forLine(notes: List<GeniusNote>, line: String): List<GeniusNote> {
        val text = normalize(line)
        if (text.isEmpty()) return emptyList()
        return notes.filter { note ->
            val fragment = normalize(note.fragment)
            if (isShort(text)) return@filter note.fragment.lineSequence().any { normalize(it) == text }
            fragment.isNotEmpty() && (fragment.contains(text) || text.contains(fragment) ||
                note.fragment.lineSequence().any { part -> normalize(part).let { it.length >= 6 && (text.contains(it) || it.contains(text)) } })
        }.sortedWith(compareByDescending<GeniusNote> { it.verified }.thenByDescending { it.accepted }.thenByDescending { it.votes })
    }
}
