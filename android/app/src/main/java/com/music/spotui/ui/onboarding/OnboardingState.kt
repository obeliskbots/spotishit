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

package com.music.spotui.ui.onboarding

import android.content.Context
import com.music.spotui.modes.AppModes

/**
 * Progress of the first-start experience (`spotishit_onboarding`).
 *
 * A new install walks through the welcome steps, the optional sign-in and the setup screen that
 * installs the default extensions. Installs that already chose their listening modes before this
 * flow existed are recorded as finished on the first read, so updating never shows it again.
 */
object OnboardingState {
    private const val PREFS = "spotishit_onboarding"
    private const val KEY_STATE = "state"
    private const val KEY_STEP = "step"

    /** The welcome steps or the setup screen still have to run. */
    const val PENDING = "pending"

    /** The welcome steps are finished; the setup screen has not completed yet. */
    const val SETUP = "setup"

    /** Everything is finished. */
    const val DONE = "done"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Returns the stored state, migrating installs that predate this flow to [DONE]. */
    @JvmStatic
    fun state(context: Context): String {
        val prefs = prefs(context)
        prefs.getString(KEY_STATE, null)?.let { return it }
        val initial = if (AppModes.isChosen(context)) DONE else PENDING
        prefs.edit().putString(KEY_STATE, initial).commit()
        return initial
    }

    /** True once the whole first-start experience has finished. */
    @JvmStatic
    fun isDone(context: Context): Boolean = state(context) == DONE

    /** True while the setup screen still has to run. */
    @JvmStatic
    fun needsSetup(context: Context): Boolean = state(context) != DONE

    /** Records that the welcome steps finished and the setup screen is next. */
    fun welcomeFinished(context: Context) {
        prefs(context).edit().putString(KEY_STATE, SETUP).remove(KEY_STEP).commit()
    }

    /** Records that the setup screen finished. */
    fun finish(context: Context) {
        prefs(context).edit().putString(KEY_STATE, DONE).remove(KEY_STEP).commit()
    }

    /**
     * Marks the separate playback-account prompt as shown because onboarding offers extra
     * accounts after permissions.
     */
    fun skipPlaybackAccountPrompt(context: Context) {
        context.applicationContext.getSharedPreferences("spotify_playback", Context.MODE_PRIVATE)
            .edit().putBoolean("setup_seen", true).apply()
    }

    /** The welcome step to resume at, for example after the app restarts to change language. */
    fun resumeStep(context: Context): String? = prefs(context).getString(KEY_STEP, null)

    /** Stores the welcome step to resume at after a restart. */
    fun saveStep(context: Context, step: String) {
        prefs(context).edit().putString(KEY_STEP, step).commit()
    }
}
