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
package com.music.spotui.power

import android.content.Context
import android.os.SystemClock
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.lyrics.ForegroundTrim

/**
 * Decides whether the lyrics screen's "Keep screen on while playing" may hold the display on.
 *
 * The display is the largest power draw of a phone left open on the lyrics. While charging it
 * stays on as chosen. Otherwise it is released while Android's battery saver, a low battery or
 * Spotishit's Battery saver is on, and, when [PowerMode.idleScreenSleeps] is on, after
 * [IDLE_LIMIT_MS] without a touch; the display then turns off after Android's own screen timeout.
 * A touch keeps it on again. "Always" in the lyrics settings is not limited.
 */
object ScreenAwake {
    /** Time without a touch after which the lyrics screen lets the display sleep. */
    const val IDLE_LIMIT_MS = 30L * 60_000L

    /** True when the lyrics screen may keep the display on now while music plays. */
    @JvmStatic
    fun whilePlaying(context: Context): Boolean {
        val conditions = BackgroundBudget.conditions(context)
        val last = ForegroundTrim.lastInteractionAt()
        val since = if (last <= 0L) 0L else SystemClock.uptimeMillis() - last
        return allowed(
            limitIdle = PowerMode.idleScreenSleeps(context),
            charging = conditions.charging,
            saving = conditions.powerSave || conditions.lowBattery || conditions.appSaver,
            sinceTouchMs = since,
        )
    }

    internal fun allowed(limitIdle: Boolean, charging: Boolean, saving: Boolean, sinceTouchMs: Long): Boolean = when {
        charging -> true
        saving -> false
        limitIdle && sinceTouchMs >= IDLE_LIMIT_MS -> false
        else -> true
    }
}
