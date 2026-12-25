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

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log

/**
 * Ends the app's processes after the listener closed the app by swiping it away from the recent
 * apps (see PlaybackService.onTaskRemoved).
 *
 * The playback service has stopped by then. A short wait lets the system finish the service stop,
 * which also writes pending preferences to storage; the app's other processes of the same user
 * (sign-in and lyrics pages) end next, and the main process last. Extension processes are isolated
 * services bound by the main process, so the system ends them with it. The lock screen wallpaper
 * process stays, because the system shows it as the wallpaper whether or not the app runs.
 */
object AppExit {
    private const val TAG = "SpotishitExit"
    private const val SETTLE_MS = 400L
    private const val WALLPAPER_PROCESS = ":lockglow"

    /**
     * Ends the app's processes shortly after the playback service stopped, or after [delayMs]
     * when it is called as a fallback in case the service stays bound and never stops. Main thread.
     */
    fun closeAfterStop(context: Context, delayMs: Long = SETTLE_MS) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ close(app) }, delayMs)
    }

    /**
     * Whether a page of the app is open. Android keeps the empty task of a finished page that is
     * left out of the recent apps, such as the one after a widget was placed; it does not count.
     */
    internal fun hasOpenPage(manager: ActivityManager): Boolean = manager.appTasks.any { it.taskInfo.numActivities > 0 }

    private fun close(context: Context) {
        val me = Process.myPid()
        val manager = context.getSystemService(ActivityManager::class.java)
        // The listener opened the app again within the wait: it stays.
        if (runCatching { manager != null && hasOpenPage(manager) }.getOrDefault(false)) {
            Log.i(TAG, "opened again before closing; the app stays")
            return
        }
        val others = runCatching { manager?.runningAppProcesses.orEmpty() }.getOrDefault(emptyList())
            .filter { it.pid != me && it.processName.startsWith(context.packageName) && !it.processName.endsWith(WALLPAPER_PROCESS) }
        for (process in others) runCatching { Process.killProcess(process.pid) }
        Log.i(TAG, "closed by the listener: ended ${others.size} other process(es) and the main process")
        Process.killProcess(me)
    }
}
