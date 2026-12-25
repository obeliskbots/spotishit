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

package com.music.spotui.data.entity

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import com.music.spotui.ui.DateText

/** An artist of an album: the [name], the catalog [id] and the address of the profile picture, each empty when unknown. */
data class AlbumArtist(val name: String, val id: String = "", val image: String = "")

/**
 * What the album page shows around the songs, as the catalog gives it: the release date and how
 * exact it is, the kind of release, the record label and the copyright lines. Every field is
 * empty when the catalog does not state it.
 */
data class AlbumDetails(
    /** The release date as an ISO date or date-time ("2019-03-29", "2019-03-29T00:00:00Z", "2019"). */
    val releaseDate: String = "",
    /** How exact [releaseDate] is: "day", "month" or "year"; empty when unknown. */
    val precision: String = "",
    /** The kind of release in lower case: "album", "single", "ep", "compilation"; empty when unknown. */
    val type: String = "",
    val label: String = "",
    /** Copyright lines, each with its © or ℗ sign. */
    val copyrights: List<String> = emptyList(),
    /** The album's Spotify id, used to save it to the library; empty when unknown. */
    val id: String = "",
    /** The artists of the album with their pictures. */
    val artists: List<AlbumArtist> = emptyList(),
    /** Other releases of the album's first artist. */
    val moreBy: List<AlbumsModel> = emptyList(),
) {
    /** The four-digit release year, or empty when the date is unknown. */
    val year: String get() = yearOf(releaseDate)

    /** The release date written out for [locale] (see [longDate]); empty when unknown. */
    fun dateText(locale: Locale = Locale.getDefault()): String = longDate(releaseDate, precision, locale)

    /**
     * The small print under the album's songs: the label when no copyright line already names
     * it, then the copyright lines.
     */
    fun creditLines(): List<String> {
        val namedLabel = label.trim().takeIf { name ->
            name.isNotEmpty() && copyrights.none { it.contains(name, ignoreCase = true) }
        }
        return listOfNotNull(namedLabel) + copyrights
    }

    companion object {
        /** The year at the start of a stored date, or empty when there is none. */
        @JvmStatic
        fun yearOf(date: String): String {
            val head = date.trim().take(4)
            return if (head.length == 4 && head.all(Char::isDigit) && head != "0000") head else ""
        }

        /**
         * The release date written out in [locale]: the full date for day precision ("March 29,
         * 2019"), the month and year for month precision, the year alone otherwise. A date
         * without a stated precision is written in full when it carries a month and a day.
         */
        @JvmStatic
        fun longDate(date: String, precision: String, locale: Locale): String {
            val year = yearOf(date)
            if (year.isEmpty()) return ""
            val parsed = runCatching { LocalDate.parse(date.trim().take(10)) }.getOrNull()
            return when {
                parsed == null || precision == "year" -> year
                precision == "month" -> DateText.of(parsed, "yMMMM", locale)
                else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(parsed)
            }
        }

        /** The release kind shown before the year, as on the official album page. */
        @JvmStatic
        fun kindLabel(type: String): String = when (type.lowercase()) {
            "single" -> "Single"
            "ep" -> "EP"
            "compilation" -> "Compilation"
            "audiobook" -> "Audiobook"
            else -> "Album"
        }

        /**
         * A copyright line with its sign: "C" lines get ©, "P" lines get ℗, unless the text
         * already starts with a sign. Blank text gives null.
         */
        @JvmStatic
        fun copyrightLine(text: String, type: String?): String? {
            val clean = text.trim().takeIf { it.isNotEmpty() } ?: return null
            val signed = clean.startsWith("©") || clean.startsWith("℗") ||
                clean.startsWith("(C)", ignoreCase = true) || clean.startsWith("(P)", ignoreCase = true)
            val sign = when (type?.uppercase()) {
                "C" -> "©"
                "P" -> "℗"
                else -> null
            }
            return if (signed || sign == null) clean else "$sign $clean"
        }
    }
}

/** An album's songs together with the details shown around them on the album page. */
data class AlbumPage(
    val songs: List<SongsModel>,
    val details: AlbumDetails,
)
