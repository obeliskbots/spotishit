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
package com.music.spotui.cache

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/**
 * Lets the app do less while Android reports that the phone is hot.
 *
 * Android publishes a thermal status from none to shutdown. With "Cool down when the phone is hot"
 * on (the default), Spotishit maps it to a heat level that [BackgroundBudget] and the moving
 * backgrounds read:
 *
 * - [WARM] (moderate): no history-based predictions, whole-song or library caching, and the
 *   lyrics, lock screen and Now Playing backgrounds stay still.
 * - [HOT] (severe): rows on screen and opened pages are no longer cached ahead, and Now Playing
 *   shows the cover instead of a Canvas video.
 * - [CRITICAL] (critical and above): only the next song is prepared.
 *
 * Playback itself is never stopped or lowered in quality. The level is read when asked and cached
 * for [SNAPSHOT_MS]; a listener registered by [install] drops the cache when the status changes.
 */
object ThermalGuard {
    private const val TAG = "SpotishitThermal"

    /** The preference in `settings_prefs`; on unless the user turned it off. */
    const val KEY = "thermal_cool_down"
    private const val PREFS = "settings_prefs"

    const val NONE = 0
    const val WARM = 1
    const val HOT = 2
    const val CRITICAL = 3

    private const val SNAPSHOT_MS = 5_000L

    /** Shortest time between two "phone is warm" notices. */
    private const val NOTICE_GAP_MS = 30 * 60_000L

    @Volatile
    private var cachedLevel = NONE

    @Volatile
    private var cachedAtMs = -SNAPSHOT_MS

    @Volatile
    private var installed = false

    @Volatile
    private var noticeAtMs = -NOTICE_GAP_MS

    @Volatile
    private var lastLevel = NONE

    /** The heat level for an Android thermal [status], or [NONE] when cooling down is [enabled] off. */
    @JvmStatic
    fun level(status: Int, enabled: Boolean): Int = when {
        !enabled -> NONE
        status >= PowerManager.THERMAL_STATUS_CRITICAL -> CRITICAL
        status >= PowerManager.THERMAL_STATUS_SEVERE -> HOT
        status >= PowerManager.THERMAL_STATUS_MODERATE -> WARM
        else -> NONE
    }

    /** Whether the user lets Spotishit cool down when the phone is hot. */
    @JvmStatic
    fun enabled(context: Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
    }.getOrDefault(true)

    /**
     * The current heat level, read at most once every [SNAPSHOT_MS]. The battery mode
     * ([com.music.spotui.power.PowerMode.heatFloor]) sets the lowest level returned.
     */
    @JvmStatic
    fun level(context: Context?): Int {
        val floor = com.music.spotui.power.PowerMode.heatFloor(context)
        if (context == null) return floor
        val now = SystemClock.elapsedRealtime()
        if (now - cachedAtMs < SNAPSHOT_MS) return maxOf(cachedLevel, floor)
        val status = runCatching {
            context.applicationContext.getSystemService(PowerManager::class.java)?.currentThermalStatus
        }.getOrNull() ?: PowerManager.THERMAL_STATUS_NONE
        val value = level(status, enabled(context))
        cachedLevel = value
        cachedAtMs = now
        return maxOf(value, floor)
    }

    /** True when moving backgrounds should stay still. */
    @JvmStatic
    fun still(context: Context?): Boolean = level(context) >= WARM

    /** True when Now Playing should show the cover instead of a Canvas video. */
    @JvmStatic
    fun coverOnly(context: Context?): Boolean = level(context) >= HOT

    /** Drops the cached level, for example after the setting changed. */
    @JvmStatic
    fun invalidate() {
        cachedAtMs = -SNAPSHOT_MS
        BackgroundBudget.invalidate()
    }

    /**
     * Listens for thermal status changes for the life of the process. A change drops the cached
     * level and, when the phone becomes warm, shows one notice at most every half hour.
     */
    @JvmStatic
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        runCatching {
            val power = app.getSystemService(PowerManager::class.java) ?: return
            power.addThermalStatusListener(ContextCompat.getMainExecutor(app)) { status -> changed(app, status) }
        }.onFailure { Log.w(TAG, "thermal listener unavailable: ${it.javaClass.simpleName}") }
    }

    private fun changed(app: Context, status: Int) {
        val value = level(status, enabled(app))
        cachedLevel = value
        cachedAtMs = SystemClock.elapsedRealtime()
        BackgroundBudget.invalidate()
        val before = lastLevel
        lastLevel = value
        if (value != before) Log.i(TAG, "thermal status=$status level=$value")
        if (shouldNotify(before, value, cachedAtMs, noticeAtMs)) {
            noticeAtMs = cachedAtMs
            AppNotice.show(
                app,
                Lang.t("Your phone is warm, so Spotishit is doing less in the background until it cools down"),
                AppNoticeKind.INFO,
                5_000L,
            )
        }
    }

    /** Whether a change from [before] to [now] deserves a notice, given when the last one was shown. */
    internal fun shouldNotify(before: Int, now: Int, atMs: Long, lastNoticeMs: Long): Boolean =
        before == NONE && now >= WARM && atMs - lastNoticeMs >= NOTICE_GAP_MS
}
