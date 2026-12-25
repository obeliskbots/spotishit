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
package com.music.spotui.preview

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Chooses the preview clip that belongs to a song from a catalogue's search results.
 *
 * A result must name the same title (after featured artists and punctuation are set aside), share
 * the lead artist, and carry the same version words: a "Sped Up" or "Live" song only matches a
 * result that says so, and a plain song never matches a remix. When both lengths are known they
 * must lie within [MAX_LENGTH_GAP_MS] of each other; a closer length wins between equal results.
 */
object PreviewMatch {
    /** The largest difference in length between a song and its clip's full track. */
    const val MAX_LENGTH_GAP_MS = 12_000L

    /** One search result: the full track's title, artists and length, and its clip's address. */
    data class Candidate(val title: String, val artist: String, val durationMs: Long, val url: String)

    private val VERSION_WORDS = listOf(
        "sped up", "speed up", "slowed", "reverb", "nightcore", "remix", "live", "acoustic", "instrumental",
        "karaoke", "edit", "mix", "version", "demo", "cover", "unplugged", "extended",
    )

    private val FEATURING = Regex("""\s*[(\[]\s*(feat|ft|featuring|with)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val TRAILING_FEAT = Regex("""\s+(feat|ft|featuring)\.?\s+.*$""", RegexOption.IGNORE_CASE)
    private val BRACKETS = Regex("""[(\[][^)\]]*[)\]]""")
    private val DASH_PART = Regex("""\s+-\s+.*$""")
    private val ACCENTS = Regex("""\p{Mn}+""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

    /** The best result for the song [title] by [artist] of length [durationMs], or null. */
    fun best(candidates: List<Candidate>, title: String, artist: String, durationMs: Long): Candidate? {
        val wantedCore = core(title)
        if (wantedCore.isEmpty()) return null
        val wantedVersion = versionWords(title)
        val lead = leadArtist(artist)
        return candidates
            .filter { it.url.isNotBlank() }
            .filter { core(it.title) == wantedCore }
            .filter { versionWords(it.title) == wantedVersion }
            .filter { lead.isEmpty() || artistMatches(lead, it.artist) }
            .filter { durationMs <= 0L || it.durationMs <= 0L || abs(it.durationMs - durationMs) <= MAX_LENGTH_GAP_MS }
            .minByOrNull { if (durationMs > 0L && it.durationMs > 0L) abs(it.durationMs - durationMs) else MAX_LENGTH_GAP_MS }
    }

    /** The title without featured artists, bracketed or dashed version notes and punctuation. */
    fun core(title: String): String {
        var text = FEATURING.replace(title, " ")
        text = TRAILING_FEAT.replace(text, "")
        text = BRACKETS.replace(text, " ")
        text = DASH_PART.replace(text, "")
        return words(text)
    }

    /** The version words a title names anywhere, in a fixed order. */
    fun versionWords(title: String): Set<String> {
        val text = " " + words(FEATURING.replace(title, " ")) + " "
        return VERSION_WORDS.filter { word -> text.contains(" $word ") || text.contains(" ${word}ed ") }
            .map { if (it == "speed up") "sped up" else it }
            .toSortedSet()
    }

    /** The first artist of a credit such as "A, B & C feat. D". */
    fun leadArtist(artist: String): String {
        val first = artist.split(",", "&", " x ", " X ", " feat", " ft.", " with ", ";", "/").firstOrNull().orEmpty()
        return words(first)
    }

    private fun artistMatches(lead: String, candidateArtist: String): Boolean {
        val other = words(candidateArtist)
        if (other.isEmpty()) return false
        return other == lead || other.startsWith("$lead ") || other.contains(" $lead") || lead.startsWith("$other ")
    }

    /** Lowercase letters and digits separated by single spaces, with accents removed. */
    fun words(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "")
        return NON_WORD.replace(plain.lowercase(Locale.ROOT).replace("&", " and "), " ").trim()
    }
}
