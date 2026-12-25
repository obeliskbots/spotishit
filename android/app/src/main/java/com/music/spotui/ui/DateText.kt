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

package com.music.spotui.ui

import android.text.format.DateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/** Dates and times as the app's language writes them, for example "Dec 9", "9. Dez." or "12月9日". */
object DateText {
    /**
     * [date] with the parts that [skeleton] names, such as "MMMd" for a day and a short month or "jm"
     * for a time. The language decides their order, their separators and between 12 and 24 hours.
     */
    @JvmStatic
    @JvmOverloads
    fun of(date: TemporalAccessor, skeleton: String, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)

    /** The day [date]: "Dec 9" in the year of [today] and "Dec 9, 2024" in any other. */
    fun day(date: LocalDate, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String =
        of(date, if (date.year == today.year) "MMMd" else "yMMMd", locale)

    /** A full [hour] of the day: "1 PM", or "13:00" in a language that would write the hour as a bare number. */
    fun hour(hour: Int, locale: Locale = Locale.getDefault()): String {
        val time = LocalTime.of(hour, 0)
        return of(time, "j", locale).takeUnless { it.all(Char::isDigit) } ?: of(time, "jm", locale)
    }
}
