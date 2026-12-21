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

package com.music.spotui.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.Surface
import androidx.navigation.NavController
import com.music.spotui.lyrics.SpicyPerformance
import java.lang.ref.WeakReference

/**
 * The phone app's window: the main activity and its navigation controller, for code outside
 * Compose that opens screens (links from other apps, Settings shortcuts), and the orientation
 * rule. Phones stay in portrait; tablets, unfolded foldables, car head units and other large
 * windows rotate freely and use the same screens, laid out for their width.
 */
object AppWindow {
    @Volatile
    private var owner = WeakReference<Activity>(null)

    @Volatile
    private var navRef = WeakReference<NavController>(null)

    /** The main activity, or null while none is shown. */
    @JvmStatic
    fun activity(): Activity? = owner.get()

    /** The main activity's navigation controller, or null before the app's screens are shown. */
    @JvmStatic
    fun nav(): NavController? = navRef.get()

    /** Records the navigation controller of the app's screens. */
    @JvmStatic
    fun nav(controller: NavController) {
        if (navRef.get() !== controller) navRef = WeakReference(controller)
    }

    /** Records [activity] as the main activity. */
    @JvmStatic
    fun attach(activity: Activity) {
        owner = WeakReference(activity)
    }

    /**
     * Keeps phones in portrait and lets other screens rotate: a window whose shorter side is at
     * least 600 dp, (Android 11 and later) a display at least 480 by 840 dp, a car, and any display
     * whose natural orientation is landscape, such as a car head unit or a landscape tablet.
     * Called on start and after each size change, so a foldable that opens or closes picks the
     * right rule.
     */
    @JvmStatic
    fun orient(activity: Activity) {
        val free = runCatching {
            val configuration = activity.resources.configuration
            var wide = configuration.smallestScreenWidthDp >= 600
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = activity.windowManager.maximumWindowMetrics.bounds
                val density = activity.resources.displayMetrics.density
                val shorter = minOf(bounds.width(), bounds.height()) / density
                val longer = maxOf(bounds.width(), bounds.height()) / density
                wide = wide || (shorter >= 480f && longer >= 840f)
            }
            val car = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_CAR
            wide || car || naturallyLandscape(activity)
        }.getOrDefault(false)
        activity.requestedOrientation = if (free) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /**
     * Whether the display is wider than tall at its natural rotation (rotation 0), as on car head
     * units and many tablets; phones are taller than wide at that rotation.
     */
    private fun naturallyLandscape(activity: Activity): Boolean {
        @Suppress("DEPRECATION")
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display?.rotation ?: Surface.ROTATION_0
        } else {
            activity.windowManager.defaultDisplay.rotation
        }
        val metrics = activity.resources.displayMetrics
        val wider = metrics.widthPixels > metrics.heightPixels
        val turned = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        return if (turned) !wider else wider
    }

    /**
     * Reports the app as hidden when [activity], the main activity, stops. A stop of an older
     * instance while a newer one is shown is ignored.
     */
    @JvmStatic
    fun stopped(activity: Activity) {
        val current = owner.get()
        if (current != null && current !== activity && !current.isFinishing && !current.isDestroyed) return
        SpicyPerformance.foreground(false)
    }

    /** Forgets [activity] once it is destroyed. */
    @JvmStatic
    fun destroyed(activity: Activity) {
        if (owner.get() === activity) owner = WeakReference(null)
    }
}
