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

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.music.spotui.MainActivity
import com.music.spotui.lyrics.SpicyPerformance

/**
 * Tracks the app's own opaque screens in this process other than the main activity, such as the
 * Vibes studio, the Spotify accounts screen or the widget settings.
 *
 * The main activity reports when the app comes to the front and leaves it
 * ([SpicyPerformance.foreground]). While one of these other screens is in front the app is still
 * in use, so the work that runs once the app is hidden (artwork memory released after 3 s, a
 * renderer pass after 15 s, the background memory reclaim) waits until the last of them has
 * stopped. A screen of this kind opened while the app is hidden, for example widget settings from
 * the home screen, counts as the app being in front while it is shown. Translucent and floating
 * activities (pickers and hand-offs drawn over another screen) and activities that finish before
 * they are shown are not counted. Main thread only.
 */
object StartedScreens : Application.ActivityLifecycleCallbacks {
    private val shown = HashSet<Activity>()
    private var mainStarted = false
    private var hidePending = false
    private var registered = false

    @JvmStatic
    fun register(app: Application) {
        if (registered) return
        registered = true
        // Registration happens once playback is attached, which on a cold start is after the main
        // activity has started, so its start was not seen here. The main activity reports itself
        // in front when it starts, which gives its current state.
        mainStarted = SpicyPerformance.inFront()
        app.registerActivityLifecycleCallbacks(this)
    }

    /**
     * Called before the app is reported hidden. Returns true, and remembers the request, while
     * another screen of the app is in front; the report then follows when that screen stops.
     */
    @JvmStatic
    fun deferHide(): Boolean {
        if (shown.isEmpty()) {
            hidePending = false
            return false
        }
        hidePending = true
        return true
    }

    /** Called when the app is reported in front. */
    @JvmStatic
    fun shownAgain() {
        hidePending = false
    }

    @SuppressLint("ResourceType")
    private fun counts(activity: Activity): Boolean {
        if (activity is MainActivity || activity.isFinishing) return false
        // The attribute array must be in ascending order: windowIsFloating, then windowIsTranslucent.
        val attrs = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsFloating, android.R.attr.windowIsTranslucent))
        return try {
            !attrs.getBoolean(0, false) && !attrs.getBoolean(1, false)
        } finally {
            attrs.recycle()
        }
    }

    override fun onActivityStarted(activity: Activity) {
        if (activity is MainActivity) {
            mainStarted = true
            return
        }
        if (!counts(activity)) return
        val first = shown.isEmpty()
        shown.add(activity)
        // Opened while the app was hidden (the main activity is stopped and nothing hides later).
        if (first && !mainStarted && !hidePending && !SpicyPerformance.inFront()) SpicyPerformance.foreground(true)
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity is MainActivity) {
            mainStarted = false
            return
        }
        if (!shown.remove(activity) || shown.isNotEmpty() || mainStarted) return
        hidePending = false
        if (SpicyPerformance.inFront()) SpicyPerformance.foreground(false)
    }

    override fun onActivityDestroyed(activity: Activity) {
        // A screen destroyed without a stop (rare) must not keep the app counted as in front.
        if (shown.remove(activity) && shown.isEmpty() && !mainStarted && SpicyPerformance.inFront()) {
            hidePending = false
            SpicyPerformance.foreground(false)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
