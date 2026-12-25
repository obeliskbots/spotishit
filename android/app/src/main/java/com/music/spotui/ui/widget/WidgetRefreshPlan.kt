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

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log

/** Plans the redraw at the next change of what the widgets show that follows the time of day. */
internal object WidgetRefreshPlan {
    private const val TAG = "SpotishitWidgets"

    /** Broadcast that redraws the widgets when the greeting or the part of the day changes. */
    const val ACTION_REFRESH = "com.music.spotui.widget.REFRESH"

    /**
     * How late the planned redraw may come while the phone is awake. Without a window of its own an
     * alarm may be late by three quarters of the time it was planned ahead, which can be a whole evening.
     */
    private const val WINDOW_MS = 15L * 60L * 1000L

    /** What the placed widgets show that changes with the time of day, as of the last drawing. */
    fun clockShown(app: Context): Int = WidgetState.prefs(app).getInt(WidgetState.KEY_CLOCK, WidgetClock.ALL)

    /** Whether a placed widget shows rows of the Home feed, so that loading it again is of use. */
    fun showsHome(context: Context): Boolean =
        clockShown(context.applicationContext) and WidgetClock.HOME != 0

    /** When the planned redraw is due, 0 without one, and -1 while this process has not looked at it. Worker only. */
    private var plannedAt = -1L

    /**
     * Asks for a redraw at the next change of what the widgets show ([shown], see [WidgetClock]),
     * without waking the device, and takes a planned one back when nothing they show will change.
     * A planned redraw is set anew only when it is [renewed] or would come too late, so one that
     * is due but was not delivered yet is kept.
     */
    fun plan(app: Context, shown: Int, renewed: Boolean = false) {
        if (shown != clockShown(app)) WidgetState.prefs(app).edit().putInt(WidgetState.KEY_CLOCK, shown).apply()
        val next = WidgetClock.next(shown, System.currentTimeMillis())
        if (next == 0L && plannedAt == 0L) return
        if (next != 0L && !renewed && plannedAt in 1L..next) return
        val intent = Intent(app, WidgetActionReceiver::class.java).setAction(ACTION_REFRESH)
        val pending = PendingIntent.getBroadcast(app, ACTION_REFRESH.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            val alarms = app.getSystemService(AlarmManager::class.java)
            if (next == 0L) alarms.cancel(pending) else alarms.setWindow(AlarmManager.RTC, next, WINDOW_MS, pending)
            plannedAt = next
        }.onFailure { Log.w(TAG, "The widget refresh could not be scheduled", it) }
    }
}
