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

import android.util.Log
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel

/** The name under which caching ahead writes to the log, the same as that of [PlaybackCache]. */
internal const val PREFETCH_TAG = "PlaybackCache"

/** One song to be cached ahead, with its place in the order of the work. */
internal class PrefetchJob(
    val song: SongsModel,
    val tier: Tier,
    /** Whether the whole song is wanted, not only its start. */
    val wholeSong: Boolean,
    /** The number of the offer the song came with. Within a priority a newer offer goes first. */
    val batch: Long,
    /** The place of the song in its offer. */
    val index: Int,
    /** For [Tier.VISIBLE]: the number of the screen's report the song came with. */
    val visibleGen: Long = 0L,
) : Comparable<PrefetchJob> {
    val trackId: String get() = song.spotifyTrackId
    val key = song.spotifyTrackId to tier

    /** True for a song nothing asks for now: a predicted one, one of the library or a favourite. */
    val isSpeculative: Boolean get() = tier > Tier.CONTEXT

    override fun compareTo(other: PrefetchJob): Int {
        val byTier = tier.ordinal.compareTo(other.tier.ordinal)
        if (byTier != 0) return byTier
        val byBatch = other.batch.compareTo(batch)
        return if (byBatch != 0) byBatch else index.compareTo(other.index)
    }

    /** Writes to the log what became of this job. */
    fun log(what: String) {
        Log.i(PREFETCH_TAG, "predictive cache $tier '${song.title}': $what")
    }
}
