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
 * User settings for the storage limit and the playback cache. Stored in the `spotishit_cache`
 * preferences.
 *
 * The storage limit covers everything Spotishit keeps on the phone, the total Android shows as
 * "User data" plus "Cache" on the app's storage page. [StorageBudget] measures it and holds the
 * image and web caches to their shares; the cached songs receive what is left
 * ([songBudgetBytes]), so the total stays within the limit.
 *
 * Until the user picks a limit, it is chosen automatically ([refreshAutomaticLimit]): everything
 * outside the cached songs plus a song allowance taken from the free space
 * ([automaticLimitBytes]): 5 GB when the device has room for it, otherwise 2 GB, and smaller steps
 * down to 250 MB on a nearly full device. The automatic choice is re-evaluated on every cache
 * sweep, so it follows the free space as it changes.
 *
 * The limit actually enforced is [effectiveLimitBytes]: the chosen limit, lowered when the device
 * does not have room for it, so the app never fills the last part of the storage.
 */
object CacheSettings {

    private const val PREFS = "spotishit_cache"
    private const val KEY_LIMIT = "limit_bytes"
    private const val KEY_AUTO = "auto_limit_bytes"
    private const val KEY_SMART = "smart_prefetch"
    private const val KEY_CELLULAR_FULL = "cellular_full_tracks"
    private const val KEY_DEEP = "deep_cache_favorites"
    private const val KEY_SONG_BUDGET = "song_budget_bytes"

    /**
     * Sizes use decimal units, as Android's storage page does, so a limit and the space shown in
     * Settings read the same as the figures Android shows for the app.
     */
    const val GB: Long = 1_000_000_000L

    /** The largest automatic song allowance, used when the device has room for it. */
    const val DEFAULT_LIMIT_BYTES: Long = 5L * GB

    const val MB: Long = 1_000_000L

    /**
     * Automatic song allowances, largest first. The first one that fits in the room left beyond
     * [reserveBytes] is used; the last one is used when none fits.
     */
    private val AUTOMATIC_STEPS: LongArray = longArrayOf(5L * GB, 2L * GB, 1L * GB, 500L * MB, 250L * MB)

    /**
     * Song allowance of the automatic limit on the TV build. Televisions have little storage and
     * play mostly from the paired phone and extensions, so they keep a small cache unless the
     * user picks more.
     */
    const val TV_DEFAULT_LIMIT_BYTES: Long = 500L * MB

    /** The smallest storage limit accepted. */
    const val MIN_LIMIT_BYTES: Long = 250L * MB

    /** The largest storage limit that can be typed in Settings: 4 TB. */
    const val MAX_LIMIT_BYTES: Long = 4_000L * GB

    /**
     * Binary units used by versions up to 2.1, which stored a "1 GB" choice as 1,073,741,824
     * bytes. Such a limit now reads as 1.1 GB, so [limitBytes] converts it once ([decimalLimit]).
     */
    private const val GIB: Long = 1024L * 1024L * 1024L
    private const val MIB: Long = 1024L * 1024L

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the limit is chosen automatically, because the user has not picked one. */
    fun isAutomatic(context: Context): Boolean = !prefs(context).contains(KEY_LIMIT)

    /**
     * The storage limit in force before free space is taken into account: the user's choice, or
     * the automatic limit when the user has not picked one.
     */
    @JvmStatic
    fun limitBytes(context: Context): Long {
        val stored = prefs(context)
        if (stored.contains(KEY_LIMIT)) {
            val saved = stored.getLong(KEY_LIMIT, DEFAULT_LIMIT_BYTES)
            val decimal = decimalLimit(saved)
            if (decimal != saved) stored.edit().putLong(KEY_LIMIT, decimal).apply()
            return decimal.coerceAtLeast(MIN_LIMIT_BYTES)
        }
        if (stored.contains(KEY_AUTO)) return stored.getLong(KEY_AUTO, DEFAULT_LIMIT_BYTES).coerceAtLeast(MIN_LIMIT_BYTES)
        if (com.music.spotui.BuildConfig.IS_TV) return TV_DEFAULT_LIMIT_BYTES
        // No sweep has measured the storage yet. An installation that already holds cached songs
        // keeps the previous 5 GB allowance until the first sweep measures it, so nothing is
        // removed on the strength of a guess; a fresh installation starts from the free space.
        if (hasCachedMedia(context)) return DEFAULT_LIMIT_BYTES
        return automaticLimitBytes(volume(context), 0L)
    }

    /**
     * The bytes the cached songs may use: what the storage limit left after everything else at
     * the last sweep. Before the first sweep, the storage limit itself.
     */
    fun songBudgetBytes(context: Context): Long {
        val stored = prefs(context)
        return if (stored.contains(KEY_SONG_BUDGET)) stored.getLong(KEY_SONG_BUDGET, 0L) else limitBytes(context)
    }

    /** Stores the song budget a sweep computed (see [songBudgetBytes]). */
    internal fun recordSongBudget(context: Context, bytes: Long) {
        val stored = prefs(context)
        if (stored.getLong(KEY_SONG_BUDGET, -1L) != bytes) stored.edit().putLong(KEY_SONG_BUDGET, bytes).apply()
    }

    /** Saves a new limit and asks the cache to apply it. */
    fun setLimitBytes(context: Context, bytes: Long) {
        prefs(context).edit().putLong(KEY_LIMIT, bytes.coerceAtLeast(MIN_LIMIT_BYTES)).apply()
        PlaybackCache.onLimitChanged(context)
    }

    /**
     * The decimal limit a limit saved by version 2.1 or earlier stands for: a whole number of
     * binary gigabytes, or the old 256 MB minimum and 512 MB step, becomes the same number of
     * decimal units, so a "1 GB" choice is 1,000,000,000 bytes again. Limits saved in decimal
     * units are returned unchanged; none of them is a whole number of binary gigabytes.
     */
    internal fun decimalLimit(saved: Long): Long = when {
        saved >= GIB && saved % GIB == 0L -> saved / GIB * GB
        saved == 256L * MIB -> 250L * MB
        saved == 512L * MIB -> 500L * MB
        else -> saved
    }

    /**
     * Reads a limit typed in Settings, such as "750", "1.5" or "2,5 GB". A unit written after the
     * number (MB, GB or TB, or just M, G or T) wins; otherwise the number is read in gigabytes
     * when [gigabytes] is set and in megabytes when it is not. Returns -1 when the text is not a
     * positive number. The result is not checked against [MIN_LIMIT_BYTES] or [MAX_LIMIT_BYTES].
     */
    @JvmStatic
    fun parseLimit(text: String, gigabytes: Boolean): Long {
        val cleaned = text.trim().lowercase(java.util.Locale.ROOT).replace(" ", "")
        val match = Regex("^([0-9]+(?:[.,][0-9]+)?)([mgt]b?)?$").find(cleaned) ?: return -1L
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return -1L
        if (number <= 0.0 || number.isNaN() || number.isInfinite()) return -1L
        val unit = when (match.groupValues[2].firstOrNull()) {
            'm' -> MB
            'g' -> GB
            't' -> 1_000L * GB
            else -> if (gigabytes) GB else MB
        }
        val bytes = number * unit
        if (bytes > Long.MAX_VALUE / 2) return -1L
        // Rounded to whole megabytes, so "1.3333 GB" is stored as 1,333 MB.
        return Math.round(bytes / MB) * MB
    }

    /**
     * Formats a storage limit exactly, for Settings: whole gigabytes as "5 GB", other sizes of a
     * gigabyte or more with up to two decimals ("1.25 GB"), and smaller ones in megabytes ("750 MB").
     */
    @JvmStatic
    fun formatLimit(bytes: Long): String {
        if (bytes >= GB) {
            if (bytes % GB == 0L) return "${bytes / GB} GB"
            val text = java.math.BigDecimal.valueOf(bytes).divide(java.math.BigDecimal.valueOf(GB))
                .setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            return "$text GB"
        }
        return "${Math.round(bytes.toDouble() / MB)} MB"
    }

    /** Returns to the automatic limit and asks the cache to apply it. */
    fun useAutomaticLimit(context: Context) {
        prefs(context).edit().remove(KEY_LIMIT).apply()
        PlaybackCache.onLimitChanged(context)
    }

    /**
     * Picks the automatic song allowance for a device with [volume] whose cache already uses [usedBytes]:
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
     * Recomputes the automatic storage limit and stores it: [outsideBytes], everything outside
     * the cached songs, plus the song allowance for a cache that holds [songBytes] (on the TV
     * build, [TV_DEFAULT_LIMIT_BYTES]). Called by the cache sweep, which has measured both.
     * Returns the stored value.
     */
    fun refreshAutomaticLimit(context: Context, songBytes: Long, outsideBytes: Long): Long {
        val allowance = if (com.music.spotui.BuildConfig.IS_TV) TV_DEFAULT_LIMIT_BYTES else automaticLimitBytes(volume(context), songBytes)
        val value = outsideBytes.coerceAtLeast(0L) + allowance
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
     * Whether whole songs may be cached ahead on mobile data. On by default, so songs keep
     * playing when the connection drops; when off, only the opening seconds are cached ahead on
     * a metered network, which is enough for an instant start. A choice the user saved is kept.
     */
    fun cellularFullTracks(context: Context): Boolean = prefs(context).getBoolean(KEY_CELLULAR_FULL, true)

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
     * Limits offered as one tap on the Storage limit page, filtered by [maxSelectableBytes]. Any
     * other size can be typed there. Read from Java (CacheSettingsUi).
     */
    val CHOICES_BYTES: LongArray = longArrayOf(500L * MB) + longArrayOf(1, 2, 5, 10, 20, 50, 100).map { it * GB }

    /**
     * The largest limit the device can hold now: what the app already stores ([usedBytes]) plus
     * the free space beyond [reserveBytes].
     */
    fun maxSelectableBytes(context: Context, usedBytes: Long): Long {
        val volume = volume(context)
        if (volume.totalBytes <= 0L) return limitBytes(context)
        return (usedBytes + volume.freeBytes - reserveBytes(volume)).coerceAtLeast(MIN_LIMIT_BYTES)
    }

    /**
     * The storage limit enforced while the app stores [usedBytes]: the user's limit, lowered
     * when the device lacks room.
     */
    fun effectiveLimitBytes(context: Context, usedBytes: Long): Long =
        minOf(limitBytes(context), maxSelectableBytes(context, usedBytes)).coerceAtLeast(MIN_LIMIT_BYTES)

    /** Formats [bytes] for Settings and logs in decimal units, for example "4.7 GB", "820 MB", or "256 kB". */
    fun format(bytes: Long): String {
        val gb = bytes.toDouble() / GB
        if (gb >= 10.0) return String.format(java.util.Locale.US, "%.0f GB", gb)
        if (gb >= 1.0) return String.format(java.util.Locale.US, "%.1f GB", gb)
        if (bytes >= MB) return String.format(java.util.Locale.US, "%.0f MB", bytes.toDouble() / MB)
        return "${(bytes / 1000L).coerceAtLeast(0L)} kB"
    }
}
