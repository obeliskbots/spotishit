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

package com.music.spotui

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Whether this process serves the listener yet: a page of the app was opened, or its playback
 * service started. The system also starts the app for something small, such as drawing the quick
 * settings tile whenever the shade is opened, a daily job or a redraw of the widgets. Work that
 * prepares the app for the listener (songs made ready ahead, the Connect connection, the Home feed)
 * waits here until there is one: it took several seconds of processor time and a dozen requests for
 * every such start.
 */
internal object AppUse {
    private var begun = false
    private val waiting = ArrayList<() -> Unit>()

    /** Runs [work] now when the app is in use, and otherwise as soon as it is. */
    fun whenUsed(work: () -> Unit) {
        synchronized(waiting) {
            if (!begun) {
                waiting += work
                return
            }
        }
        work()
    }

    /** The app is in use from now on. Called on the main thread. */
    fun begin() {
        val due = synchronized(waiting) {
            begun = true
            waiting.toList().also { waiting.clear() }
        }
        due.forEach { it() }
    }

    /** Begins with the first page of the app that opens, before that page is built. */
    fun watch(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = opened()

            // Android 8 and 9 don't make the call above.
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = opened()

            private fun opened() {
                app.unregisterActivityLifecycleCallbacks(this)
                begin()
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
