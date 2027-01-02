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

import android.app.Activity
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import com.music.spotui.auto.CarDevice
import com.music.spotui.cache.ThermalGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The battery mode chosen under Settings › Battery.
 *
 * - [STANDARD]: everything Spotishit offers runs as designed.
 * - [SAVER]: work that costs energy without changing what plays is left out. Backgrounds hold
 *   still and the beat analysis behind them stops, Now Playing shows the cover instead of a
 *   Canvas video, decorations hang still and particles are not drawn, songs on screen or from
 *   listening history are not cached ahead, the hidden "Count plays on Spotify" page does not run, sources
 *   are asked one at a time, idle extensions are closed sooner, unchecked files are not decoded
 *   for the lossless check, and the screen is held at 60 Hz.
 * - [EXTREME]: everything in [SAVER], plus a pure black (AMOLED) theme, and only the next song
 *   is prepared ahead.
 *
 * The modes reuse the heat levels of [ThermalGuard]: [SAVER] counts as at least
 * [ThermalGuard.WARM] and [EXTREME] as at least [ThermalGuard.HOT], so every place that already
 * does less while the phone is hot also does less in these modes. Phones that Android reports as
 * low on memory start in [SAVER] until the listener picks a mode.
 *
 * In [STANDARD], while "Follow Android's battery saver" is on ([followsSystem]), Android's battery
 * saver or a low battery that is not charging also counts as [ThermalGuard.WARM], so visuals hold
 * still exactly when the phone asks apps to save energy.
 */
object PowerMode {
    const val STANDARD = 0
    const val SAVER = 1
    const val EXTREME = 2

    /** Names and descriptions shown in Settings, in mode order. */
    @JvmField
    val NAMES = arrayOf("Off", "Battery saver", "Extreme")

    @JvmField
    val DETAILS = arrayOf(
        "Everything runs as usual",
        "Still visuals, less work ahead",
        "Saver plus a pure black theme",
    )

    private const val PREFS = "spotishit_power"
    private const val KEY = "mode"
    private const val KEY_FOLLOW = "follow_system"
    private const val KEY_IDLE_SCREEN = "idle_screen"

    /** How long the reading of Android's battery state is reused. */
    private const val SYSTEM_MS = 15_000L

    /** Battery level below which an unplugged phone counts as saving. */
    private const val LOW_BATTERY_PERCENT = 15

    @Volatile
    private var followCached: Boolean? = null

    @Volatile
    private var idleScreenCached: Boolean? = null

    @Volatile
    private var systemAtMs = -SYSTEM_MS

    @Volatile
    private var systemSavingNow = false

    @Volatile
    private var cached = -1

    private val modeFlow = MutableStateFlow(STANDARD)

    /** The current mode, for screens that follow it. Read [mode] once first so it is loaded. */
    val state: StateFlow<Int> = modeFlow.asStateFlow()

    private fun app(context: Context?): Context? =
        context?.applicationContext ?: runCatching { com.music.spotui.MyApplication.instance }.getOrNull()

    /** The current mode. */
    @JvmStatic
    fun mode(context: Context?): Int {
        val known = cached
        if (known >= 0) return known
        val app = app(context) ?: return STANDARD
        val stored = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, -1)
        val value = if (stored in STANDARD..EXTREME) stored else defaultMode(app)
        cached = value
        modeFlow.value = value
        return value
    }

    /** Whether the listener has picked a mode, rather than the phone's default being used. */
    @JvmStatic
    fun chosen(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, -1) in STANDARD..EXTREME

    /**
     * The mode used until the listener picks one: [SAVER] on phones with little memory. A car feeds
     * the app from its own battery and draws the screens itself, so nothing is saved there.
     */
    @JvmStatic
    fun defaultMode(context: Context): Int = if (!CarDevice.isCar(context) && lowMemoryPhone(context)) SAVER else STANDARD

    private fun lowMemoryPhone(context: Context): Boolean = runCatching {
        val activity = context.getSystemService(android.app.ActivityManager::class.java)
        val memory = android.app.ActivityManager.MemoryInfo()
        activity?.getMemoryInfo(memory)
        activity?.isLowRamDevice == true || memory.totalMem in 1 until LOW_MEMORY_BYTES
    }.getOrDefault(false)

    /** Stores [value] and applies it at once. */
    @JvmStatic
    fun set(context: Context, value: Int) {
        val mode = value.coerceIn(STANDARD, EXTREME)
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, mode).apply()
        cached = mode
        modeFlow.value = mode
        ThermalGuard.invalidate()
        com.music.spotui.cache.BackgroundBudget.invalidate()
        runCatching { com.music.spotui.stream.ThemeStore.init(app) }
        runCatching { com.music.spotui.playcount.PlayCountMirror.settingChanged(app) }
        com.music.spotui.lockscreen.LockGlow.batteryModeChanged(app)
    }

    /** True in [SAVER] and [EXTREME]. */
    @JvmStatic
    fun saving(context: Context?): Boolean = mode(context) >= SAVER

    /** True in [EXTREME]. */
    @JvmStatic
    fun extreme(context: Context?): Boolean = mode(context) == EXTREME

    /** The lowest [ThermalGuard] heat level the mode applies. */
    @JvmStatic
    fun heatFloor(context: Context?): Int = when (mode(context)) {
        EXTREME -> ThermalGuard.HOT
        SAVER -> ThermalGuard.WARM
        else -> if (followsSystem(context) && systemSaving(context)) ThermalGuard.WARM else ThermalGuard.NONE
    }

    /** True while Spotishit follows Android's battery saver (on unless switched off). */
    @JvmStatic
    fun followsSystem(context: Context?): Boolean {
        followCached?.let { return it }
        val app = app(context) ?: return true
        val value = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FOLLOW, true)
        followCached = value
        return value
    }

    @JvmStatic
    fun setFollowsSystem(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FOLLOW, on).apply()
        followCached = on
        ThermalGuard.invalidate()
    }

    /**
     * True while Android's battery saver is on, or the battery is below [LOW_BATTERY_PERCENT] and
     * not charging. Read at most once every [SYSTEM_MS].
     */
    @JvmStatic
    fun systemSaving(context: Context?): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - systemAtMs < SYSTEM_MS) return systemSavingNow
        val app = app(context) ?: return false
        val power = app.getSystemService(PowerManager::class.java)
        val battery = app.getSystemService(BatteryManager::class.java)
        val saver = runCatching { power?.isPowerSaveMode }.getOrNull() == true
        val percent = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
            .getOrNull()?.takeIf { it in 0..100 } ?: 100
        val charging = runCatching { battery?.isCharging }.getOrNull() == true
        systemSavingNow = saver || (!charging && percent < LOW_BATTERY_PERCENT)
        systemAtMs = now
        return systemSavingNow
    }

    /**
     * True while the lyrics screen may let the display sleep after a long time without a touch
     * (see [ScreenAwake]); on unless switched off.
     */
    @JvmStatic
    fun idleScreenSleeps(context: Context?): Boolean {
        idleScreenCached?.let { return it }
        val app = app(context) ?: return true
        val value = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_IDLE_SCREEN, true)
        idleScreenCached = value
        return value
    }

    @JvmStatic
    fun setIdleScreenSleeps(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_IDLE_SCREEN, on).apply()
        idleScreenCached = on
    }

    /**
     * Holds [activity]'s window at the display's 60 Hz mode while saving, and lets Android choose
     * again otherwise. Displays without a 60 Hz mode at the current resolution are left alone.
     */
    @JvmStatic
    fun applyWindow(activity: Activity) {
        runCatching {
            val window = activity.window ?: return
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else {
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay
            } ?: return
            val attributes: WindowManager.LayoutParams = window.attributes
            val wanted = if (saving(activity)) {
                val current = display.mode
                display.supportedModes
                    .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                    .filter { it.refreshRate in 59f..61f }
                    .minByOrNull { it.refreshRate }
                    ?.modeId ?: 0
            } else {
                0
            }
            if (attributes.preferredDisplayModeId != wanted) {
                attributes.preferredDisplayModeId = wanted
                window.attributes = attributes
            }
        }
    }

    /** Total memory below which a phone starts in [SAVER]. */
    private const val LOW_MEMORY_BYTES = 3L * 1024L * 1024L * 1024L
}
