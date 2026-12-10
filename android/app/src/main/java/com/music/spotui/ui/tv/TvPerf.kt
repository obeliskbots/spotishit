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

package com.music.spotui.ui.tv

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Device capability profile for the TV interface.
 *
 * Many televisions and set-top boxes run Android on 1-2 GB of RAM, a 32-bit user space and a
 * weak GPU that has to fill a 1080p or 4K surface. The TV screens read this profile to decide how
 * large artwork is decoded, whether focus changes are animated and whether backdrops crossfade.
 * The profile is computed once per process from values the system reports.
 */
object TvPerf {

    private const val TAG = "TvPerf"

    @Volatile
    private var initialized = false

    /** True on devices with limited memory, a 32-bit user space or the low-RAM flag. */
    @Volatile
    var lowEnd: Boolean = false
        private set

    /** True when the user turned animations off in the system settings. */
    @Volatile
    var reduceMotion: Boolean = false
        private set

    /** Width in pixels used to decode full-screen backdrops. */
    @Volatile
    var backdropWidthPx: Int = 1280
        private set

    /** Height in pixels used to decode full-screen backdrops. */
    @Volatile
    var backdropHeightPx: Int = 720
        private set

    /** Whether focus changes scale the focused element with an animation. */
    val animateFocus: Boolean get() = !lowEnd && !reduceMotion

    /** Whether backdrop changes crossfade instead of switching at once. */
    val crossfadeBackdrops: Boolean get() = !lowEnd && !reduceMotion

    /** Whether small decorative animations (equalizer bars, glows) run continuously. */
    val ambientAnimations: Boolean get() = !lowEnd && !reduceMotion

    /** Delay before a focus change updates the backdrop, so fast scrolling does not load images. */
    val backdropDebounceMs: Long get() = if (lowEnd) 420L else 160L

    /** Whether backdrops are drawn with a light GPU blur (API 31 and later, not on low-end devices). */
    val blurBackdrops: Boolean get() = !lowEnd && Build.VERSION.SDK_INT >= 31

    /** Blur radius of backdrops when [blurBackdrops] is on. */
    val backdropBlur: Dp get() = 6.dp

    /** Reads the device profile. Safe to call more than once. */
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(info) }
        val totalMb = info.totalMem / (1024L * 1024L)
        val memoryClass = am?.memoryClass ?: 256
        val lowRamFlag = am?.isLowRamDevice == true
        val is32Bit = Build.SUPPORTED_64_BIT_ABIS.isEmpty()
        val cores = Runtime.getRuntime().availableProcessors()
        lowEnd = lowRamFlag ||
            (totalMb in 1..2600) ||
            memoryClass <= 192 ||
            is32Bit ||
            cores <= 2
        val animatorScale = runCatching {
            Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        reduceMotion = animatorScale == 0f

        val metrics = app.resources.displayMetrics
        val screenW = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(960)
        val screenH = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(540)
        // Backdrops are decoded at the panel width (at most 1920 pixels) so they stay sharp under
        // the light blur; low-end devices decode at roughly half the panel width.
        val scale = if (lowEnd) 0.5f else 1f
        backdropWidthPx = (screenW * scale).toInt().coerceIn(640, 1920)
        backdropHeightPx = (screenH * scale).toInt().coerceIn(360, 1080)
        initialized = true
        Log.i(
            TAG,
            "profile lowEnd=$lowEnd totalMb=$totalMb memoryClass=$memoryClass lowRam=$lowRamFlag " +
                "is32Bit=$is32Bit cores=$cores reduceMotion=$reduceMotion backdrop=${backdropWidthPx}x$backdropHeightPx",
        )
    }
}
