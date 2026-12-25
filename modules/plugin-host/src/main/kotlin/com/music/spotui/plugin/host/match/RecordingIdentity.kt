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

/**
 * Judges whether the recording a source found can be the requested track, from the title and
 * artists the source reports for it.
 *
 * Every source that searches by title and artist does its own matching. The host applies this
 * check to all of them, because some were written elsewhere and it only sees what they report. It
 * therefore refuses a result only when its own title or artists say that it is another recording;
 * anything the host cannot tell is left to the source.
 */
object RecordingIdentity {

    /** What is known of a recording. Entries of [artists] may hold several names joined with ", ". */
    data class Recording(
        val title: String,
        val artists: List<String>,
        val isrc: String? = null,
        val album: String? = null,
    )

    /**
     * Why [found] is another recording than [wanted], or null when nothing says so.
     *
     * - An ISRC that is equal on both sides settles that it is the same recording.
     * - A word in the result's title that marks another version (see [VersionWords]), or a named
     *   version ("Twin Version"), is refused when the track's title does not carry it. A different
     *   cut of the same performance, such as a radio edit, is left to the source. So is a language
     *   that only one of the titles names; two different languages are two recordings.
     * - The result's artists must include one of the track's artists, also in another spelling (see
     *   [Spelling]), or its title must name one, as uploads often do. Names written in different
     *   scripts pass, because a stage name need not be spelled like the name in the other script.
     *
     * [complete] states that [found] is the full catalogue entry of a source that knows no ISRC.
     * Then the track's own version and the guests its title names must appear in the entry too, and
     * every performer the entry lists must be known from the track: an uploader's own version often
     * names the original artist first and the uploader second.
     */
    fun mismatch(wanted: Recording, found: Recording, complete: Boolean = false): String? {
        if (!wanted.isrc.isNullOrBlank() && wanted.isrc.equals(found.isrc, ignoreCase = true)) return null

        val wantedText = " ${VersionWords.fold(wanted.title)} "
        val foundText = " ${VersionWords.fold(found.title)} "
        val wantedNames = names(wanted.artists)
        val marks = VersionWords.compare(wanted.title, found.title, wantedNames)
        val added = marks.found - marks.wanted
        if (added.isNotEmpty()) return "its title marks another version (${added.joinToString()})"
        versionNames(found.title).firstOrNull { " $it " !in wantedText }?.let { return "it is the $it version" }
        if (VersionWords.languagesDiffer(titles(wanted), titles(found))) return "it is the version in another language"
        if (complete) {
            missing(wanted, found)?.let { return it }
        }

        val expected = wantedNames.filter { VersionWords.fold(it).isNotEmpty() }
        val performers = names(found.artists).filter { VersionWords.fold(it).isNotEmpty() }
        if (expected.isEmpty() || performers.isEmpty()) return null
        // Performers the track does not name, among those whose names can be compared at all.
        val strangers = performers.filter { performer ->
            expected.none { isSameName(it, performer) } && expected.any { sameScript(it, performer) }
        }
        val credited = expected.any { name -> performers.any { isSameName(name, it) } || " ${VersionWords.fold(name)} " in foundText }
        return when {
            !credited && strangers.size == performers.size -> "its artist is ${found.artists.joinToString()}"
            complete -> strangers.firstOrNull { " ${VersionWords.fold(it)} " !in wantedText }?.let { "it lists another performer ($it)" }
            else -> null
        }
    }

    /**
     * What the title of [wanted] states that the entry [found] does not carry, or null when
     * nothing is missing: its kind of version, its named version, or the guests on it. Of several
     * named versions, as in "(10 Minute Version) (Taylor's Version)", one is enough with [oneName].
     */
    fun missing(wanted: Recording, found: Recording, oneName: Boolean = false): String? {
        val entry = " ${VersionWords.fold(found.title)} ${VersionWords.fold(found.album.orEmpty())} "
        val marks = VersionWords.compare(wanted.title, found.title, names(wanted.artists)).wanted
        if (marks.isNotEmpty() && marks.none { it in VersionWords.of(entry) }) return "it is not marked as ${marks.joinToString()}"
        val (stated, unstated) = versionNames(wanted.title).partition { " $it " in entry }
        if (unstated.isNotEmpty() && !(oneName && stated.isNotEmpty())) return "it is not the ${unstated.first()} version"
        val credits = entry + VersionWords.fold(found.artists.joinToString(" ")) + " "
        val guests = guests(wanted.title)
        return guests.firstOrNull()?.takeIf { guests.none { " $it " in credits } }?.let { "it is without $it" }
    }

    private fun titles(recording: Recording): List<String> = listOfNotNull(recording.title, recording.album)

    /** True when [name] is the name of [artist], perhaps in another spelling or script. */
    fun isSameName(artist: String, name: String): Boolean = VersionWords.isNameOf(artist, name) || Spelling.alike(artist, name)

    private fun names(artists: List<String>): List<String> =
        artists.flatMap { it.split(", ", "、") }
            .map { it.replace(VersionWords.BRACKETED, " ").trim() }
            .filter { it.isNotEmpty() }

    /** The names of the versions a title states, such as "twin" for "Cupid - Twin Ver.". */
    private fun versionNames(title: String): List<String> {
        val suffixes = VersionWords.BRACKETED.findAll(title).map { it.value } +
            title.replace(VersionWords.BRACKETED, " ").split(VersionWords.DASH).drop(1)
        return suffixes.mapNotNull { suffix ->
            val text = VersionWords.fold(suffix)
            NAMED_VERSION.matchEntire(text)?.groupValues?.get(1)
                ?.takeIf { !UNNAMED.matches(it) && (VersionWords.of(text) - VersionWords.CUTS).isEmpty() }
        }.toList()
    }

    /** The folded names of the guests a title states, as in "Stay (with Justin Bieber)". */
    private fun guests(title: String): List<String> {
        val clause = FEATURE.find(title)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return emptyList()
        return clause.split(NAME_SEPARATOR).map(VersionWords::fold).filter { it.isNotEmpty() }
    }

    /** True when both names have letters of the same script. */
    private fun sameScript(a: String, b: String): Boolean = scripts(a).any { it in scripts(b) }

    private fun scripts(text: String): Set<Character.UnicodeScript> =
        text.filter { it.isLetter() }.map { Character.UnicodeScript.of(it.code) }.toSet()

    private val FEATURE = Regex(
        "[(\\[]\\s*(?:feat|ft|featuring|with)\\b\\.?([^)\\]]*)[)\\]]|\\s(?:feat|ft|featuring)\\b\\.?\\s+(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val NAME_SEPARATOR = Regex(",|&|\\sand\\s", RegexOption.IGNORE_CASE)
    private val NAMED_VERSION = Regex("(.+) (?:version|ver)")

    /** Version names that say nothing about the recording. */
    private val UNNAMED = Regex(
        "(?:(?:\\d{4}|the|full|full length|album|single|original|explicit|radio|main|lp|studio|mono|stereo|standard|" +
            "official|hd|hq|mv|video|music|lyric|lyrics|audio|remaster|remastered|short|long|international|" +
            "us|uk|film|movie|soundtrack|tv|performance|dance|practice|choreography)(?: |$))+",
    )
}
