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

package com.music.spotui.ui.widget

import com.music.spotui.dj.DjWidgetBridge
import java.util.Calendar

/**
 * Which parts of the drawn widgets change with the time of day, and when they change next.
 *
 * A widget that shows a song has none of them, so nothing has to be redrawn for it later. The
 * values are combined as bits and stored, because the app's process is usually gone when the next
 * change is due.
 */
internal object WidgetClock {
    /** The greeting is shown. */
    const val GREETING = 1

    /** Picks for this part of the day, or the line about the DJ's mix for it. */
    const val DAY_PART = 2

    /** Rows of the Home feed, which is loaded again together with the redraw. */
    const val HOME = 4

    /** Colours of the wallpaper or of the system's light or dark mode. */
    const val PHONE_LOOK = 8

    /** What is assumed until the widgets were drawn once by this version. */
    const val ALL = GREETING or DAY_PART or HOME or PHONE_LOOK

    /** Hours at which the greeting or the part of the day changes. */
    private val HOURS = intArrayOf(4, 5, 8, 12, 17, 21, 22)

    /** The hours of the day at which widgets that show [shown] are drawn again. */
    fun hours(shown: Int): List<Int> = HOURS.filter { hour ->
        shown and (HOME or PHONE_LOOK) != 0 ||
            (shown and GREETING != 0 && WidgetLayoutRules.greeting(hour) != WidgetLayoutRules.greeting(hour - 1)) ||
            (shown and DAY_PART != 0 && part(hour) != part(hour - 1))
    }

    /** The first time after [now] at which widgets that show [shown] change, or 0 when they do not. */
    fun next(shown: Int, now: Long): Long {
        val hours = hours(shown).ifEmpty { return 0L }
        val at = Calendar.getInstance().apply { timeInMillis = now }
        val next = hours.firstOrNull { it > at.get(Calendar.HOUR_OF_DAY) }
        if (next == null) at.add(Calendar.DAY_OF_YEAR, 1)
        at.set(Calendar.HOUR_OF_DAY, next ?: hours.first())
        at.set(Calendar.MINUTE, 0)
        at.set(Calendar.SECOND, 5)
        at.set(Calendar.MILLISECOND, 0)
        return at.timeInMillis
    }

    private fun part(hour: Int): String = DjWidgetBridge.partName(
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 30)
        }.timeInMillis,
    )
}
