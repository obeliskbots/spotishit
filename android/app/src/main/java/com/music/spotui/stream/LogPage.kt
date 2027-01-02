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
import com.music.spotui.auto.CarDevice
import com.music.spotui.diag.DiagnosticLog
import com.music.spotui.diag.LogFiles

/** Settings > About > Debug log: opens and shares the log, and sets for how long and how much of it is kept. */
internal object LogPage {
    const val TITLE = "Debug log"

    /** Shows the page. [view] opens the page with the lines of the log. */
    @JvmStatic
    fun page(context: Context, host: SoundSettings.Host, view: Runnable) {
        host.open(TITLE, "About") {
            val content = host.content()
            val limits = DiagnosticLog.limits(context)
            fun keep(megabytes: Int = limits.megabytes, days: Int = limits.days) {
                DiagnosticLog.keep(context, megabytes, days)
                page(context, host, view)
            }
            SettingsKit.group(content)
            SettingsKit.row(content, null, "View log", "", view)
            // A car has no app to share with.
            if (!CarDevice.isCar(context)) SettingsKit.row(content, null, "Share log", "", false) { DiagnosticLog.share(context) }
            SettingsRows.group(context, content, "Keep for")
            SettingsRows.chips(
                context, content, LogFiles.DAYS.map(::daysName).toTypedArray(),
                LogFiles.DAYS.indexOf(limits.days), { keep(days = LogFiles.DAYS[it]) }, null,
            )
            SettingsRows.group(context, content, "Size")
            SettingsRows.chips(
                context, content, LogFiles.SIZES.map { "$it MB" }.toTypedArray(),
                LogFiles.SIZES.indexOf(limits.megabytes), { keep(megabytes = LogFiles.SIZES[it]) }, null,
            )
        }
    }

    private fun daysName(days: Int): String = when (days) {
        0 -> "Always"
        1 -> "1 day"
        else -> "$days days"
    }
}
