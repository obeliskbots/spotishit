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
package com.music.spotui.stream

import android.content.Context
import android.os.Build
import android.util.Log

/**
 * Remembers whether the license service accepts this device's DRM module for Direct.
 *
 * Some older phones carry a DRM module whose license requests are answered with HTTP 403 for
 * every track, while the same account plays on other phones. Each attempt still costs several
 * seconds and starts the separate sign-in process, and while Direct counts as available the
 * dispatcher defers uncached extensions to it. After [REFUSED_TRACKS] different tracks are
 * refused on this system build without a single Direct start, Direct is treated as unavailable on
 * this device for [RECHECK_MS]. A system update (a new build fingerprint) or one successful start
 * clears the verdict.
 *
 * The record is kept in the private `spotishit_direct_device` preferences. Rate limits (HTTP 429)
 * are not refusals and never count.
 */
object DirectDeviceVerdict {
    private const val TAG = "SpotishitDirect"
    private const val PREFS = "spotishit_direct_device"
    private const val KEY_BUILD = "build"
    private const val KEY_TRACKS = "refused_tracks"
    private const val KEY_UNTIL = "unavailable_until"
    private const val KEY_SUCCEEDED = "succeeded"

    /** Distinct refused tracks, without any Direct start, that mark the device as refused. */
    internal const val REFUSED_TRACKS = 3

    /** How long the verdict holds before Direct is tried once more. */
    internal const val RECHECK_MS = 7L * 24L * 60L * 60L * 1000L

    @Volatile
    private var cachedUntil: Long = -1L

    /** True while Direct is considered unavailable on this device. */
    @JvmStatic
    fun unavailable(context: Context?): Boolean {
        val app = context?.applicationContext ?: return false
        var until = cachedUntil
        if (until < 0L) {
            until = load(app)
            cachedUntil = until
        }
        return until > System.currentTimeMillis()
    }

    /** Records a license refusal for [trackKey] with [reason]; HTTP 429 is ignored. */
    @JvmStatic
    fun noteRefusal(context: Context?, trackKey: String?, reason: String?) {
        val app = context?.applicationContext ?: return
        if (trackKey.isNullOrEmpty() || !isDeviceRefusal(reason)) return
        val prefs = prefs(app)
        if (prefs.getBoolean(KEY_SUCCEEDED, false)) return
        val tracks = prefs.getStringSet(KEY_TRACKS, emptySet()).orEmpty().toMutableSet()
        tracks += trackKey
        val editor = prefs.edit().putStringSet(KEY_TRACKS, tracks)
        if (tracks.size >= REFUSED_TRACKS) {
            val until = System.currentTimeMillis() + RECHECK_MS
            editor.putLong(KEY_UNTIL, until).putStringSet(KEY_TRACKS, emptySet())
            cachedUntil = until
            Log.w(TAG, "License refused for ${tracks.size} tracks on this device; Direct is skipped until a recheck")
        }
        editor.apply()
    }

    /** Records that Direct started audio, which clears any verdict for this build. */
    @JvmStatic
    fun noteSuccess(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = prefs(app)
        if (prefs.getBoolean(KEY_SUCCEEDED, false) && cachedUntil <= 0L) return
        prefs.edit().putBoolean(KEY_SUCCEEDED, true).putStringSet(KEY_TRACKS, emptySet())
            .putLong(KEY_UNTIL, 0L).apply()
        cachedUntil = 0L
    }

    /** True when [reason] describes a license refusal rather than a rate limit. */
    internal fun isDeviceRefusal(reason: String?): Boolean {
        val text = reason?.lowercase() ?: return false
        if (text.contains("429") || text.contains("too many") || text.contains("rate limit")) return false
        return text.contains("403") && text.contains("license")
    }

    private fun load(app: Context): Long {
        val prefs = prefs(app)
        val until = prefs.getLong(KEY_UNTIL, 0L)
        if (until > 0L && until <= System.currentTimeMillis()) {
            // The recheck is due: allow Direct again, but keep counting from zero.
            prefs.edit().putLong(KEY_UNTIL, 0L).putStringSet(KEY_TRACKS, emptySet()).apply()
            return 0L
        }
        return until
    }

    private fun prefs(app: Context): android.content.SharedPreferences {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val build = Build.FINGERPRINT.orEmpty()
        if (prefs.getString(KEY_BUILD, null) != build) {
            // A different system build may carry a different DRM module: start over.
            prefs.edit().clear().putString(KEY_BUILD, build).apply()
            cachedUntil = -1L
        }
        return prefs
    }
}
