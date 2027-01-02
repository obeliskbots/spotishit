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
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock

/**
 * Decides how much speculative background work (stream lookups and audio intros fetched ahead of
 * a tap) the app may do under the current device conditions.
 *
 * Work that the user is certain to need, such as the next song in the queue, is always allowed;
 * while Data Saver is on, only the start of that song is fetched and the songs after it wait.
 * Work that only helps a possible future tap is limited:
 *
 * - Rows on screen and opened pages are prefetched with the screen on, Data Saver off, and
 *   enough battery. Battery Saver limits coverage to a small set of rows per view.
 * - On a metered network fewer rows are prefetched and intros are [METERED_INTRO_BYTES] long
 *   instead of the full intro, which is still enough for an instant start.
 * - History-based predictions run only on an unmetered network with the screen on, and whole-song
 *   caching of favourites runs only on an unmetered network while the screen is on or (outside
 *   low-RAM phones) while charging.
 * - On low-RAM phones while the screen is off, speculative deeper queue, library and deep
 *   favourite caching defer until screen on or an active remote TV viewer, keeping immediate next-
 *   track preparation intact.
 *
 * - While Android reports that the phone is hot ([ThermalGuard]), a warm phone is treated like
 *   Battery Saver, a hot phone also stops caching rows on screen and opened pages, and at the
 *   critical level only the next song is prepared.
 *
 * Conditions are read from system services and kept for [SNAPSHOT_MS] so callers on hot paths
 * (list scrolling, prefetch workers) do not repeat the binder calls.
 */
object BackgroundBudget {

    /** Kinds of background work, ordered from most to least certain to be used. */
    enum class Work { NEXT, QUEUE, VISIBLE, CONTEXT, PREDICT, DEEP }

    /** A snapshot of the device conditions that the policy reads. */
    data class Conditions(
        val screenOn: Boolean,
        val unmetered: Boolean,
        val powerSave: Boolean,
        val dataSaver: Boolean,
        val charging: Boolean,
        val batteryPercent: Int,
        val lowEnd: Boolean = false,
        /** The heat level from [ThermalGuard], [ThermalGuard.NONE] when the phone is cool. */
        val heat: Int = ThermalGuard.NONE,
        /**
         * True when the listener chose Battery saver or Extreme in Spotishit's settings
         * ([com.music.spotui.power.PowerMode]); caching for what is on screen then waits for a tap.
         */
        val appSaver: Boolean = false,
    ) {
        /**
         * True when the device asks apps to save energy, the battery is low and unplugged, or the
         * phone is warm.
         */
        val saving: Boolean get() = powerSave || lowBattery || heat >= ThermalGuard.WARM

        val lowBattery: Boolean get() = !charging && batteryPercent in 0 until LOW_BATTERY_PERCENT
    }

    /** Battery level below which an unplugged phone is treated like Battery Saver. */
    const val LOW_BATTERY_PERCENT = 20

    /** Intro length on a metered network: ~8 seconds of 256 kbps audio for instant start. */
    const val METERED_INTRO_BYTES: Long = 256L * 1024L

    /** Rows of a screen that are prefetched on a metered network (8 x 256 KB = 2 MB max). */
    const val METERED_VISIBLE_ROWS = 8

    private const val BATTERY_SAVER_VISIBLE_ROWS = 8
    private const val SNAPSHOT_MS = 3_000L

    @Volatile
    private var cached: Conditions? = null
    @Volatile
    private var cachedAtMs = 0L

    /** Whether [work] may run under [conditions]. */
    @JvmStatic
    fun allows(conditions: Conditions, work: Work): Boolean = when (work) {
        Work.NEXT -> true
        Work.QUEUE -> !conditions.dataSaver && (!conditions.lowEnd || conditions.screenOn) &&
            conditions.heat < ThermalGuard.CRITICAL
        Work.VISIBLE, Work.CONTEXT -> conditions.screenOn && !conditions.lowBattery && !conditions.dataSaver &&
            !conditions.appSaver && conditions.heat < ThermalGuard.HOT
        // Songs predicted from history are fetched while nothing asks for them, so a phone with
        // little memory or few cores does this only on a charger. Whole favourites are larger
        // downloads and are fetched only on a charger on every phone, so they never warm a phone
        // that runs on its battery.
        Work.PREDICT -> conditions.screenOn && conditions.unmetered && !conditions.saving &&
            (!conditions.lowEnd || conditions.charging)
        Work.DEEP -> conditions.unmetered && !conditions.saving && conditions.charging &&
            (conditions.screenOn || !conditions.lowEnd)
    }

    /** Whether [work] may run under the current device conditions. */
    @JvmStatic
    fun allows(context: Context, work: Work): Boolean = allows(conditions(context), work)

    /** Intro length for [conditions]: [fullBytes] on an unmetered network, less otherwise. */
    @JvmStatic
    fun introBytes(conditions: Conditions, fullBytes: Long): Long =
        if (conditions.unmetered) fullBytes else minOf(fullBytes, METERED_INTRO_BYTES)

    /** Number of rows of a screen to prefetch for [conditions], out of [fullCount]. */
    @JvmStatic
    fun visibleRows(conditions: Conditions, fullCount: Int): Int =
        when {
            !conditions.unmetered -> minOf(fullCount, METERED_VISIBLE_ROWS)
            conditions.powerSave || conditions.heat >= ThermalGuard.WARM -> minOf(fullCount, BATTERY_SAVER_VISIBLE_ROWS)
            else -> fullCount
        }

    /** Number of rows of a screen to prefetch now, out of [fullCount]. */
    @JvmStatic
    fun visibleRows(context: Context, fullCount: Int): Int = visibleRows(conditions(context), fullCount)

    /** True when the active network is not metered. */
    @JvmStatic
    fun unmetered(context: Context): Boolean = conditions(context).unmetered

    /** Whether speculative playback work may start an idle external extension process. */
    @JvmStatic
    fun mayStartExternalForPrefetch(context: Context): Boolean =
        com.music.spotui.BuildConfig.IS_TV || !lowEndDevice(context) || conditions(context).screenOn

    @Volatile
    private var lowEnd: Boolean? = null

    /**
     * True on phones with little memory or few cores (the system's low-RAM flag, under 3.5 GB of
     * memory, or four cores or fewer). Work with fixed time limits gives such phones more time.
     */
    @JvmStatic
    fun lowEndDevice(context: Context): Boolean {
        lowEnd?.let { return it }
        val activity = context.applicationContext.getSystemService(android.app.ActivityManager::class.java)
        val memory = android.app.ActivityManager.MemoryInfo()
        runCatching { activity?.getMemoryInfo(memory) }
        val value = runCatching { activity?.isLowRamDevice }.getOrNull() == true ||
            (memory.totalMem in 1 until LOW_END_MEMORY_BYTES) ||
            Runtime.getRuntime().availableProcessors() <= LOW_END_CORES
        lowEnd = value
        return value
    }

    private const val LOW_END_MEMORY_BYTES = 3_500L * 1024L * 1024L
    private const val LOW_END_CORES = 4

    /**
     * Until this time (elapsed realtime) a paired TV is in use and asking the phone to cache what it
     * shows; screen-dependent work then runs as if the phone's own screen were on.
     */
    @Volatile
    @JvmStatic
    var remoteViewerUntilMs: Long = 0L

    /** The current device conditions, read at most once every [SNAPSHOT_MS]. */
    @JvmStatic
    fun conditions(context: Context): Conditions {
        val now = SystemClock.elapsedRealtime()
        val local = localConditions(context, now)
        return if (!local.screenOn && now < remoteViewerUntilMs) local.copy(screenOn = true) else local
    }

    private fun localConditions(context: Context, now: Long): Conditions {
        cached?.let { if (now - cachedAtMs < SNAPSHOT_MS) return it }
        val app = context.applicationContext ?: context
        val fresh = read(app)
        cached = fresh
        cachedAtMs = now
        return fresh
    }

    /** Drops the stored snapshot, for example after the screen turned on or off. */
    @JvmStatic
    fun invalidate() {
        cachedAtMs = 0L
    }

    private fun read(context: Context): Conditions {
        val power = context.getSystemService(PowerManager::class.java)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val battery = context.getSystemService(BatteryManager::class.java)
        val metered = runCatching { connectivity?.isActiveNetworkMetered }.getOrNull() ?: true ||
            com.music.spotui.net.MeteredNetwork.isBuiltIn(context)
        val dataSaver = runCatching {
            connectivity?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrNull() ?: false
        val percent = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
            .getOrNull()?.takeIf { it in 0..100 } ?: 100
        return Conditions(
            screenOn = runCatching { power?.isInteractive }.getOrNull() ?: true,
            unmetered = !metered,
            powerSave = runCatching { power?.isPowerSaveMode }.getOrNull() ?: false,
            // Android's Data Saver, Spotishit's own Data saver on a metered connection, and Offline mode.
            dataSaver = (metered && (dataSaver || com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER)) ||
                com.music.spotui.net.DataMode.offlineNow(),
            charging = runCatching { battery?.isCharging }.getOrNull() ?: false,
            batteryPercent = percent,
            lowEnd = !com.music.spotui.BuildConfig.IS_TV && lowEndDevice(context),
            heat = ThermalGuard.level(context),
            appSaver = com.music.spotui.power.PowerMode.saving(context),
        )
    }
}
