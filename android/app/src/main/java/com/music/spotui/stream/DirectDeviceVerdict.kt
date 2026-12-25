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
 * [declined] holds from the first refused track on. The app then offers another source beside Direct
 * ([com.music.spotui.youtube.BuiltInYouTube]), so the songs that establish the verdict play as well.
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
    private const val KEY_DECLINED = "declined"
    private const val KEY_SUCCEEDED = "succeeded"
    private const val KEY_STARTED_AT = "started_at"

    /** Distinct refused tracks, without any Direct start, that mark the device as refused. */
    internal const val REFUSED_TRACKS = 3

    /** How long the verdict holds before Direct is tried once more. */
    internal const val RECHECK_MS = 7L * 24L * 60L * 60L * 1000L

    /** How long after its last start Direct counts as used ([usedLately]). */
    internal const val USED_LATELY_MS = 3L * 24L * 60L * 60L * 1000L

    /** The time of the last start is written again after this time. */
    private const val STARTED_STEP_MS = 60L * 60L * 1000L

    @Volatile
    private var cachedUntil: Long = -1L

    /** Called after a refusal or a first start was recorded, on the thread that reported it. */
    @Volatile
    var onChange: (() -> Unit)? = null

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

    /**
     * True once a track was refused on this system build and Direct has not started a song on it.
     * Unlike [unavailable] it does not end when the recheck is due.
     */
    fun declined(context: Context): Boolean =
        unavailable(context) || prefs(context.applicationContext).getBoolean(KEY_DECLINED, false)

    /** Records a license refusal for [trackKey] with [reason]; HTTP 429 is ignored. */
    @JvmStatic
    fun noteRefusal(context: Context?, trackKey: String?, reason: String?) {
        val app = context?.applicationContext ?: return
        if (trackKey.isNullOrEmpty() || !isDeviceRefusal(reason)) return
        val prefs = prefs(app)
        if (prefs.getBoolean(KEY_SUCCEEDED, false)) return
        val tracks = prefs.getStringSet(KEY_TRACKS, emptySet()).orEmpty().toMutableSet()
        tracks += trackKey
        val editor = prefs.edit().putStringSet(KEY_TRACKS, tracks).putBoolean(KEY_DECLINED, true)
        if (tracks.size >= REFUSED_TRACKS) {
            val until = System.currentTimeMillis() + RECHECK_MS
            editor.putLong(KEY_UNTIL, until).putStringSet(KEY_TRACKS, emptySet())
            cachedUntil = until
            Log.w(TAG, "License refused for ${tracks.size} tracks on this device; Direct is skipped until a recheck")
        }
        editor.apply()
        onChange?.invoke()
    }

    /** Whether Direct started a song in the last [USED_LATELY_MS]. */
    fun usedLately(context: Context): Boolean {
        val since = System.currentTimeMillis() - prefs(context.applicationContext).getLong(KEY_STARTED_AT, 0L)
        return since in 0L..USED_LATELY_MS
    }

    /** Records that Direct started audio, which clears any verdict for this build. */
    @JvmStatic
    fun noteSuccess(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = prefs(app)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_STARTED_AT, 0L) !in 0L..STARTED_STEP_MS) prefs.edit().putLong(KEY_STARTED_AT, now).apply()
        if (prefs.getBoolean(KEY_SUCCEEDED, false) && cachedUntil <= 0L) return
        prefs.edit().putBoolean(KEY_SUCCEEDED, true).putBoolean(KEY_DECLINED, false)
            .putStringSet(KEY_TRACKS, emptySet()).putLong(KEY_UNTIL, 0L).apply()
        cachedUntil = 0L
        onChange?.invoke()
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
        if (until > 0L && until - System.currentTimeMillis() !in 1..RECHECK_MS) {
            // The recheck is due, or was set for years ahead while the device had a wrong date:
            // allow Direct again, but keep counting from zero.
            prefs.edit().putLong(KEY_UNTIL, 0L).putStringSet(KEY_TRACKS, emptySet()).putBoolean(KEY_DECLINED, true).apply()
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
