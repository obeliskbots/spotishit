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

package com.music.spotui.ui.components

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import com.music.spotui.AppContext
import com.music.spotui.NewerAndroid
import kotlin.math.ceil

/** The frames of the phone's display, counted from the last one that was seen. For the main thread. */
internal object DisplayFrames {
    private var seenAt = 0L

    /** The time between two frames, in nanoseconds. */
    @Volatile
    var period = 16_666_667L
        private set

    /** The time from the beginning of a frame of the app until the display shows it, in nanoseconds. */
    @Volatile
    var lead = 2 * period
        private set

    /** Notes that a frame began at [now] and how fast the display runs. */
    fun seen(now: Long) {
        seenAt = now
        val display = AppContext.get()?.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        period = (1_000_000_000f / display.refreshRate.coerceAtLeast(30f)).toLong()
        if (Build.VERSION.SDK_INT >= 33) {
            if (VideoPictures.playing()) NewerAndroid.frameLead { lead = it }
        } else {
            val ready = display.appVsyncOffsetNanos + DRAWING_NANOS + display.presentationDeadlineNanos
            lead = ceil(ready / period.toDouble()).toLong() * period - display.appVsyncOffsetNanos
        }
    }

    /** When the next frame begins, in nanoseconds of uptime. */
    fun next(): Long = (SystemClock.uptimeMillis() * 1_000_000L).let { now -> now + period - Math.floorMod(now - seenAt, period) }

    /** About how long the app draws at a frame, on versions of Android that do not tell when it is shown. */
    private const val DRAWING_NANOS = 6_000_000L
}
