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

package com.music.spotui.auto

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.music.spotui.BuildConfig
import kotlin.math.roundToInt

/**
 * Whether the app runs in the car itself (Android Automotive OS), rather than on a phone that
 * projects to one through Android Auto.
 *
 * There the car's own media screen shows the library and the player, the same as for every other
 * media app. The app's activity opens only from the settings button of that screen and only while
 * the car is parked; it holds the sign-in and the settings.
 *
 * This is for the `car` build only. The phone build stays the phone app, also when somebody installs it in such a car.
 */
object CarDevice {
    /** A car's screen is read at arm's length, so the app's own pages are drawn this much larger. */
    private const val SCALE = 1.4f

    /** Whether this is the `car` build. Tests, which run on the phone build, turn it on. */
    internal var carBuild = BuildConfig.IS_CAR

    /** True for the `car` build in a car that runs Android itself. */
    @JvmStatic
    fun isCar(context: Context): Boolean =
        carBuild && context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)

    /**
     * Writes the larger density for a page of the app in a car into [change] and returns true. The
     * sizes in dp become smaller by the same factor, because Android does not derive them from an
     * overridden density. On any other device [change] stays as it is and the result is false.
     */
    @JvmStatic
    fun enlarge(base: Context, change: Configuration): Boolean {
        if (!isCar(base)) return false
        val now = base.resources.configuration
        change.densityDpi = (now.densityDpi * SCALE).roundToInt()
        change.screenWidthDp = (now.screenWidthDp / SCALE).roundToInt()
        change.screenHeightDp = (now.screenHeightDp / SCALE).roundToInt()
        change.smallestScreenWidthDp = (now.smallestScreenWidthDp / SCALE).roundToInt()
        return true
    }
}
