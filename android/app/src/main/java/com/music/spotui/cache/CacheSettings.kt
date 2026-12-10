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
package com.music.spotui.cache

import android.content.Context
import android.content.SharedPreferences
import android.os.StatFs

/**
 * User settings for the playback cache: the size limit and how far ahead the predictive cache
 * may download. Stored in the `spotishit_cache` preferences.
 *
 * Until the user picks a limit, the limit is chosen automatically from the free space
 * ([automaticLimitBytes]): 5 GB when the device has room for it, otherwise 2 GB, and smaller
 * steps down to 256 MB on a nearly full device. The automatic choice is re-evaluated on every
 * cache sweep, so it follows the free space as it changes.
 *
 * The limit the cache actually enforces is [effectiveLimitBytes]: the chosen limit, lowered when
 * the device does not have room for it, so the cache never fills the last part of the storage.
 */
object CacheSettings {

    private const val PREFS = "spotishit_cache"
    private const val KEY_LIMIT = "limit_bytes"
    private const val KEY_AUTO = "auto_limit_bytes"
    private const val KEY_SMART = "smart_prefetch"
    private const val KEY_CELLULAR_FULL = "cellular_full_tracks"
    private const val KEY_DEEP = "deep_cache_favorites"

    const val GB: Long = 1024L * 1024L * 1024L

    /** The largest automatic limit, used when the device has room for it. */
    const val DEFAULT_LIMIT_BYTES: Long = 5L * GB

    private const val MB: Long = 1024L * 1024L

    /**
     * Automatic limits, largest first. The first one that fits in the room left beyond
     * [reserveBytes] is used; the last one is used when none fits.
     */
    private val AUTOMATIC_STEPS: LongArray = longArrayOf(5L * GB, 2L * GB, 1L * GB, 512L * MB, 256L * MB)

    /**
     * Default limit on the TV build. Televisions have little storage and play mostly from the
     * paired phone and extensions, so they keep a small cache unless the user picks more.
     */
    const val TV_DEFAULT_LIMIT_BYTES: Long = 512L * 1024L * 1024L

    /**
     * The smallest limit the cache accepts. It still holds several hundred song openings, so
     * instant starts keep working on a nearly full device.
     */
    const val MIN_LIMIT_BYTES: Long = 256L * MB

    /** Limits offered in Settings, filtered by [maxSelectableBytes]. */
    val CHOICES_GB: LongArray = longArrayOf(1, 2, 3, 5, 8, 10, 15, 20, 30, 50, 75, 100, 150, 200)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the limit is chosen automatically, because the user has not picked one. */
    fun isAutomatic(context: Context): Boolean = !prefs(context).contains(KEY_LIMIT)

    /**
     * The limit in force before free space is taken into account: the user's choice, or the
     * automatic limit when the user has not picked one.
     */
    fun limitBytes(context: Context): Long {
        val stored = prefs(context)
        if (stored.contains(KEY_LIMIT)) return stored.getLong(KEY_LIMIT, DEFAULT_LIMIT_BYTES).coerceAtLeast(MIN_LIMIT_BYTES)
        if (com.music.spotui.BuildConfig.IS_TV) return TV_DEFAULT_LIMIT_BYTES
        if (stored.contains(KEY_AUTO)) return stored.getLong(KEY_AUTO, DEFAULT_LIMIT_BYTES).coerceAtLeast(MIN_LIMIT_BYTES)
        // No sweep has measured the cache yet. An installation that already holds cached songs
        // keeps the previous 5 GB default until the first sweep measures it, so nothing is
        // removed on the strength of a guess; a fresh installation starts from the free space.
        if (hasCachedMedia(context)) return DEFAULT_LIMIT_BYTES
        return automaticLimitBytes(volume(context), 0L)
    }

    /** Saves a new limit and asks the cache to apply it. */
    fun setLimitBytes(context: Context, bytes: Long) {
        prefs(context).edit().putLong(KEY_LIMIT, bytes.coerceAtLeast(MIN_LIMIT_BYTES)).apply()
        PlaybackCache.onLimitChanged(context)
    }

    /** Returns to the automatic limit and asks the cache to apply it. */
    fun useAutomaticLimit(context: Context) {
        prefs(context).edit().remove(KEY_LIMIT).apply()
        PlaybackCache.onLimitChanged(context)
    }

    /**
     * Picks the automatic limit for a device with [volume] whose cache already uses [usedBytes]:
     * the largest of [AUTOMATIC_STEPS] that fits in the cache's current size plus the free space
     * beyond [reserveBytes]. The cache's own size counts as room, so the choice does not shrink
     * as the cache fills up.
     */
    fun automaticLimitBytes(volume: Volume, usedBytes: Long): Long {
        if (volume.totalBytes <= 0L) return DEFAULT_LIMIT_BYTES
        val room = usedBytes + volume.freeBytes - reserveBytes(volume)
        return AUTOMATIC_STEPS.firstOrNull { it <= room } ?: AUTOMATIC_STEPS.last()
    }

    /**
     * Recomputes the automatic limit from a measured cache size and stores it. Called by the
     * cache sweep, which knows how much the cache holds. Returns the stored value.
     */
    fun refreshAutomaticLimit(context: Context, usedBytes: Long): Long {
        val value = automaticLimitBytes(volume(context), usedBytes)
        val stored = prefs(context)
        if (stored.getLong(KEY_AUTO, -1L) != value) stored.edit().putLong(KEY_AUTO, value).apply()
        return value
    }

    private fun hasCachedMedia(context: Context): Boolean = runCatching {
        // Media3 keeps cached spans in numbered subfolders or as ".exo" files; an empty cache
        // holds only its ".uid" marker.
        val folder = java.io.File(context.noBackupFilesDir, "media")
        folder.listFiles()?.any { it.isDirectory || it.name.endsWith(".exo") } == true
    }.getOrDefault(false)

    /** Whether the predictive cache downloads songs the user is likely to play. Defaults to on. */
    fun smartPrefetch(context: Context): Boolean = prefs(context).getBoolean(KEY_SMART, true)

    fun setSmartPrefetch(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMART, value).apply()
    }

    /**
     * Whether whole songs may be cached ahead on mobile data. Off by default: on a metered
     * network only the opening seconds are cached ahead, which is enough for an instant start.
     */
    fun cellularFullTracks(context: Context): Boolean = prefs(context).getBoolean(KEY_CELLULAR_FULL, false)

    fun setCellularFullTracks(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_CELLULAR_FULL, value).apply()
    }

    /**
     * Whether, on an unmetered network, the cache keeps whole copies of the songs the user
     * plays most. Defaults to on.
     */
    fun deepCacheFavorites(context: Context): Boolean = prefs(context).getBoolean(KEY_DEEP, true)

    fun setDeepCacheFavorites(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEEP, value).apply()
    }

    /** Free and total bytes of the volume that holds the cache. */
    data class Volume(val freeBytes: Long, val totalBytes: Long)

    fun volume(context: Context): Volume = runCatching {
        val stat = StatFs(context.noBackupFilesDir.absolutePath)
        Volume(stat.availableBytes, stat.totalBytes)
    }.getOrDefault(Volume(0L, 0L))

    /**
     * Space the cache must leave free on the volume, so downloads, updates and other apps keep
     * room to work: about 3 % of the volume, at least 1 GB and at most 3 GB.
     */
    fun reserveBytes(volume: Volume): Long = (volume.totalBytes / 32L).coerceIn(1L * GB, 3L * GB)

    /**
     * The largest limit the device can hold now: what the cache already uses plus the free
     * space beyond [reserveBytes].
     */
    fun maxSelectableBytes(context: Context, usedBytes: Long): Long {
        val volume = volume(context)
        if (volume.totalBytes <= 0L) return limitBytes(context)
        return (usedBytes + volume.freeBytes - reserveBytes(volume)).coerceAtLeast(MIN_LIMIT_BYTES)
    }

    /** The limit the cache enforces: the user's limit, lowered when the device lacks room. */
    fun effectiveLimitBytes(context: Context, usedBytes: Long): Long =
        minOf(limitBytes(context), maxSelectableBytes(context, usedBytes)).coerceAtLeast(MIN_LIMIT_BYTES)

    /** Formats [bytes] for Settings and logs, for example "4.7 GB", "820 MB", or "256 KB". */
    fun format(bytes: Long): String {
        val gb = bytes.toDouble() / GB
        if (gb >= 10.0) return String.format(java.util.Locale.US, "%.0f GB", gb)
        if (gb >= 1.0) return String.format(java.util.Locale.US, "%.1f GB", gb)
        if (bytes >= 1024L * 1024L) {
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(java.util.Locale.US, "%.0f MB", mb)
        }
        val kb = (bytes / 1024L).coerceAtLeast(0L)
        return "$kb KB"
    }
}
