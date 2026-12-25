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

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import java.util.Collections
import java.util.WeakHashMap

/**
 * The short vibrations that answer a touch. All of them go through here, so that the one switch in
 * Settings > Controls turns them off everywhere; `LibraryHooksClassVisitor` sends those of Compose
 * here as well.
 */
object Haptics {
    private const val OFF = "vibration_off"

    /** How long the vibration of [buzz] lasts. */
    private const val BUZZ_MS = 35L

    private fun prefs(context: Context) = context.getSharedPreferences("spotishit_controls", Context.MODE_PRIVATE)

    @JvmStatic
    fun on(context: Context): Boolean = !prefs(context).getBoolean(OFF, false)

    /** Whether this device can vibrate at all. */
    @JvmStatic
    fun available(context: Context): Boolean = context.getSystemService(Vibrator::class.java)?.hasVibrator() == true

    /** The views on open pages that [follow] was called for. Used on the main thread only. */
    private val following: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    @JvmStatic
    fun turn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(OFF, !on).apply()
        for (view in following) view.isHapticFeedbackEnabled = on
    }

    /** Plays [constant], one of `HapticFeedbackConstants`, on [view]. False when nothing was played. */
    @JvmStatic
    fun play(view: View, constant: Int): Boolean = on(view.context) && view.performHapticFeedback(constant)

    /** Has the vibration that Android itself plays after a long press on [view] follow the switch, also once that changes. */
    @JvmStatic
    fun follow(view: View) {
        view.isHapticFeedbackEnabled = on(view.context)
        following += view
    }

    /** Vibrates shortly for a swipe. */
    @JvmStatic
    fun buzz(context: Context) {
        if (!on(context) || !available(context)) return
        val once = VibrationEffect.createOneShot(BUZZ_MS, VibrationEffect.DEFAULT_AMPLITUDE)
        context.getSystemService(Vibrator::class.java).vibrate(once)
    }
}

/** Plays [constant] on this view while vibrations are on. */
internal fun View.haptic(constant: Int) {
    Haptics.play(this, constant)
}

/** Plays [constant], available from Android 11, or [fallback] on older versions. */
internal fun View.haptic(constant: Int, fallback: Int) = haptic(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) constant else fallback)
