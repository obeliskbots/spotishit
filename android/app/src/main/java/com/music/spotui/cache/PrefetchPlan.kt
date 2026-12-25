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
import com.music.spotui.BuildConfig
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.stream.DirectPrefetch

/** The rules of caching ahead: how many songs of a list, how much of each song, and how urgent each is. */
internal object PrefetchPlan {
    /** What a row of a list or playlist gets of its song. */
    const val PLAYLIST_INTRO_BYTES = 256L * 1024L

    /** The first rows of a playlist, which are prepared before the rest. */
    const val PLAYLIST_HEAD_ROWS = 24
    private const val PLAYLIST_DEEP_INTROS = 3
    private const val MAX_PLAYLIST_WARM_ROWS = 64

    /** Size of an instant-start copy from the source after an uncached in-process extension. */
    const val INSTANT_INTRO_BYTES = 256L * 1024L

    /** Rows at the top of an opened page that get an instant-start copy. */
    private const val INSTANT_CONTEXT_ROWS = 8

    /** The smallest song budget (see [CacheSettings.songBudgetBytes]) at which songs are cached ahead. */
    private const val MIN_PREFETCH_BUDGET_BYTES: Long = 64L * 1024L * 1024L

    /**
     * Whether songs may be cached ahead: the switches are on and the storage limit leaves the
     * cached songs at least [MIN_PREFETCH_BUDGET_BYTES], so what is cached ahead is not removed
     * again at once.
     */
    fun enabled(context: Context): Boolean =
        CacheSettings.smartPrefetch(context) && isSpotifyPlaybackCacheEnabled(context) &&
            CacheSettings.songBudgetBytes(context) >= MIN_PREFETCH_BUDGET_BYTES

    /** Whether songs of the library that nothing asks for may be cached under [conditions]. */
    fun allowsLibraryPass(conditions: BackgroundBudget.Conditions): Boolean =
        conditions.unmetered && !conditions.saving && !conditions.dataSaver &&
            (conditions.screenOn || (conditions.charging && !conditions.lowEnd))

    /** Offers a short run of nearby rows from each section before filling in those sections. */
    fun playlistWarmOrder(trackCount: Int): Sequence<Int> = sequence {
        val sections = if (trackCount >= 128) listOf(0, 4, 2, 6, 1, 3, 5, 7) else listOf(0)
        val longest = (trackCount + sections.size - 1) / sections.size
        for (offset in 0 until longest step 8) {
            for (section in sections) {
                val start = trackCount * section / sections.size
                val end = trackCount * (section + 1) / sections.size
                yieldAll((start + offset until minOf(start + offset + 8, end)).asSequence())
            }
        }
    }

    /**
     * How many songs of a list of [trackCount] get an intro: more of a [familiar] one, and never so
     * many that they fill a large part of the [cacheLimitBytes].
     */
    fun playlistIntroCount(
        conditions: BackgroundBudget.Conditions,
        trackCount: Int,
        familiar: Boolean,
        cacheLimitBytes: Long,
    ): Int {
        val capacity = cacheLimitBytes / PLAYLIST_INTRO_BYTES
        val maxTracks = if (conditions.unmetered && (familiar || trackCount <= minOf(256L, capacity / 16))) {
            minOf(MAX_PLAYLIST_WARM_ROWS.toLong(), capacity / 8)
        } else {
            8L
        }
        return BackgroundBudget.visibleRows(conditions, minOf(trackCount.toLong(), maxTracks).toInt())
    }

    /** How many songs of the queue are prepared, the next one included. */
    fun queueIntroCount(conditions: BackgroundBudget.Conditions): Int = when {
        !canPrioritizeForegroundCache(conditions) || BuildConfig.IS_TV -> 5
        conditions.powerSave -> 7
        else -> 9
    }

    /** Whether songs in front of the listener are cached without the pause after a tap. */
    fun canPrioritizeForegroundCache(conditions: BackgroundBudget.Conditions): Boolean =
        conditions.unmetered && conditions.screenOn && !conditions.lowEnd && !conditions.lowBattery && !conditions.dataSaver

    /**
     * Whether a song offered as a [whole] one is fetched to its end: on a metered network only the
     * next song, or with [onMobileData] every one, and with Data saver on none.
     */
    fun wantsWholeSong(
        whole: Boolean, tier: Tier, conditions: BackgroundBudget.Conditions, onMobileData: Boolean,
    ): Boolean = whole && !conditions.dataSaver && (conditions.unmetered || onMobileData || tier == Tier.NEXT)

    /**
     * How much of the song of [job] is cached when it does not get a whole copy. [lossless] audio
     * needs more bytes for the same seconds.
     */
    fun introBytes(job: PrefetchJob, lossless: Boolean): Long {
        val fullIntro = if (lossless) PlaybackCache.LOSSLESS_INTRO_WARM_BYTES else PlaybackCache.INTRO_WARM_BYTES
        return when (job.tier) {
            Tier.CONTEXT -> if (job.index < PLAYLIST_DEEP_INTROS) fullIntro else rowIntroBytes(lossless)
            Tier.VISIBLE, Tier.LIBRARY -> rowIntroBytes(lossless)
            else -> fullIntro
        }
    }

    private fun rowIntroBytes(lossless: Boolean): Long =
        if (lossless) PlaybackCache.LOSSLESS_INTRO_WARM_BYTES / 2L else PLAYLIST_INTRO_BYTES

    /**
     * True when [job] is close enough to being played to justify an instant-start copy. Low-end
     * phones prepare one only for the next song, to keep background work light.
     */
    fun wantsInstantCopy(job: PrefetchJob, lowEnd: Boolean): Boolean {
        if (lowEnd) return job.tier == Tier.NEXT
        return when (job.tier) {
            Tier.NEXT, Tier.VISIBLE, Tier.QUEUE -> true
            Tier.CONTEXT -> job.index < INSTANT_CONTEXT_ROWS
            else -> false
        }
    }

    /** The spacing a song cached for [tier] gets from [ExtensionPacing]. */
    fun urgencyOf(tier: Tier): ExtensionPacing.Urgency = when (tier) {
        Tier.NEXT -> ExtensionPacing.Urgency.NEXT
        Tier.QUEUE -> ExtensionPacing.Urgency.QUEUE
        Tier.VISIBLE, Tier.CONTEXT -> ExtensionPacing.Urgency.NEARBY
        Tier.PREDICT, Tier.LIBRARY, Tier.DEEP -> ExtensionPacing.Urgency.FAR
    }

    /** The kind of background work a song of [tier] is, for the limits of [BackgroundBudget]. */
    fun workOf(tier: Tier): BackgroundBudget.Work = when (tier) {
        Tier.NEXT -> BackgroundBudget.Work.NEXT
        Tier.QUEUE -> BackgroundBudget.Work.QUEUE
        Tier.VISIBLE -> BackgroundBudget.Work.VISIBLE
        Tier.CONTEXT -> BackgroundBudget.Work.CONTEXT
        Tier.PREDICT -> BackgroundBudget.Work.PREDICT
        Tier.LIBRARY -> BackgroundBudget.Work.CONTEXT
        Tier.DEEP -> BackgroundBudget.Work.DEEP
    }

    /** Priority of a Direct background copy for work of [tier], or null when it gets none. */
    fun directPriority(tier: Tier): DirectPrefetch.Priority? = when (tier) {
        Tier.NEXT -> DirectPrefetch.Priority.NEXT
        Tier.QUEUE -> DirectPrefetch.Priority.QUEUE
        Tier.VISIBLE -> DirectPrefetch.Priority.VISIBLE
        Tier.CONTEXT -> DirectPrefetch.Priority.CONTEXT
        Tier.PREDICT -> DirectPrefetch.Priority.PREDICT
        Tier.LIBRARY, Tier.DEEP -> null
    }
}
