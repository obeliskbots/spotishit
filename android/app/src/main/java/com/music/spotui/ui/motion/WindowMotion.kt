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
package com.music.spotui.ui.motion

import android.app.Activity
import android.content.Context
import android.provider.Settings
import android.view.Window
import com.music.spotui.MainActivity
import com.music.spotui.R

/**
 * Opens and closes Spotishit's own windows (dialogs, sheets made of views and the pages with an
 * activity of their own) at half the length Android gives them, as [QuickMotion] does for
 * everything inside a window.
 *
 * The system draws these animations at the speed of the phone's developer options, which an app
 * cannot change for itself. Their shorter forms are therefore resources (`res/anim/quick_*.xml`),
 * and are used only where the phone plays window animations at more than half their length, so a
 * phone set to 0.5x keeps the motion it has.
 */
object WindowMotion {
    /** Gives [activity] and the dialogs it opens the shorter motion. Called once it has its theme. */
    fun onCreated(activity: Activity) {
        if (shortens(activity)) activity.theme.applyStyle(R.style.QuickDialogs, true)
        if (isPage(activity) && shortens(activity, Settings.Global.TRANSITION_ANIMATION_SCALE)) {
            activity.window.setWindowAnimations(R.style.SettingsActivityAnimations)
        }
    }

    /** Gives a dialog that has a theme of its own the shorter motion. */
    @JvmStatic
    fun shorten(window: Window) {
        if (shortens(window.context)) window.setWindowAnimations(R.style.QuickDialogMotion)
    }

    /** The motion of a dialog that fills the screen. */
    @JvmStatic
    fun zoom(context: Context): Int =
        if (shortens(context)) R.style.QuickZoomMotion else android.R.style.Animation_Dialog

    /** Whether the phone plays the animations of [setting] longer than Spotishit's own. */
    private fun shortens(context: Context, setting: String = Settings.Global.WINDOW_ANIMATION_SCALE): Boolean {
        val scale = runCatching { Settings.Global.getFloat(context.contentResolver, setting, 1f) }.getOrDefault(1f)
        return QuickMotionRules.scaleFor(scale) < scale
    }

    /**
     * Whether [activity] slides over the page that opened it. The main activity is opened from
     * outside the app, and see-through activities have no picture of their own to move.
     */
    private fun isPage(activity: Activity): Boolean {
        if (activity is MainActivity) return false
        val style = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
        return try { !style.getBoolean(0, false) } finally { style.recycle() }
    }
}
