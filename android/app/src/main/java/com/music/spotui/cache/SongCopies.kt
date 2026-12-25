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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.di.SongPlayer
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DrivePlayback
import com.music.spotui.stream.DirectPrefetch
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking

/** Copies songs to the phone from the source a [PrefetchRoute] names, or from Google Drive, one copy of a song at a time. */
internal class SongCopies(
    private val queue: PrefetchQueue,
    listener: ListenerTurn,
    writes: CacheWrites,
) {
    /** Songs being cached now, mapped to whether the whole song is being cached. */
    private val activeTracks = ConcurrentHashMap<String, Boolean>()
    private val drive = DriveAhead(listener)
    private val orpheon = OrpheonCopies(listener, writes, drive)
    private val external = ExternalCopies(listener, writes, drive)

    /** Whether [song] is one of the downloads. */
    fun isDownload(context: Context, song: SongsModel): Boolean =
        isDownloaded(context, song) || downloadedPathForQuery(context, song.url) != null

    /** Whether Direct keeps enough of [song] to start it. */
    fun hasDirectCopy(context: Context, song: SongsModel): Boolean =
        findSpotifyCachedPath(context, song, 32L * 1024L) != null

    /** Whether a tap on [song] plays a copy on the phone or in Google Drive before it asks any source. */
    fun playsWithoutSource(context: Context, song: SongsModel): Boolean =
        isDownload(context, song) || hasDirectCopy(context, song) || DrivePlayback.ahead(context, song) != null

    /**
     * Caches the first [wantedBytes] of the song of [job], or [WHOLE_SONG], unless the same or
     * larger work for it is already running. A whole-song request waits for a running intro of
     * the same song to finish first.
     */
    fun copy(context: Context, job: PrefetchJob, route: PrefetchRoute, wantedBytes: Long) {
        val whole = wantedBytes <= 0L
        val isLargerIntro = wantedBytes > PrefetchPlan.PLAYLIST_INTRO_BYTES && job.tier == PredictiveCache.Tier.CONTEXT
        var waited = 0
        while (true) {
            val wholeRuns = activeTracks.putIfAbsent(job.trackId, whole) ?: break
            if (wholeRuns || (!whole && !isLargerIntro) || waited >= 150) return
            Thread.sleep(100)
            waited++
        }
        try {
            copyFromFirstThatServes(context, job, route, wantedBytes)
        } finally {
            activeTracks.remove(job.trackId, whole)
        }
    }

    /**
     * When an extension cannot serve the song, the next source in the order is tried, up to two
     * more, so a song NoteBurner or Sidify cannot serve still gets a copy.
     */
    private fun copyFromFirstThatServes(context: Context, job: PrefetchJob, route: PrefetchRoute, wantedBytes: Long) {
        var current = route
        val tried = HashSet<String>()
        while (!copyFrom(context, job, current, wantedBytes) && tried.size < 2) {
            tried += current.providerId
            val alternate = RouteSearch(context, job.song, job.tier, skip = tried).find() ?: return
            // A row that left the screen, or a job a newer offer of the same song replaced,
            // gets no further extension lookups. A Direct offer is still made: it only joins
            // the paced DirectPrefetch list, where newer and higher-priority offers go
            // first, and it is the only way a song the extensions ahead cannot serve gets a
            // copy before it is tapped.
            if ((queue.isStale(job) || !queue.holds(job)) && alternate !is PrefetchRoute.Direct) return
            current = alternate
        }
    }

    /** Caches the song of [job] through [route]. Returns false when the source could not serve it. */
    private fun copyFrom(context: Context, job: PrefetchJob, route: PrefetchRoute, wantedBytes: Long): Boolean {
        when (route) {
            is PrefetchRoute.Orpheon -> orpheon.copy(context, job, route, wantedBytes)
            is PrefetchRoute.External -> return external.copy(context, job, route, wantedBytes)
            is PrefetchRoute.Direct -> {
                val priority = PrefetchPlan.directPriority(job.tier)
                val queued = priority != null &&
                    DirectPrefetch.offer(context, job.song, priority, PrefetchPlan.workOf(job.tier))
                if (queued) job.log("direct-queued")
            }
        }
        return true
    }

    /** Caches a short copy of the song of [job] that a tap can start from, next to the regular work for it. */
    fun copyInstant(context: Context, job: PrefetchJob, route: PrefetchRoute.External, wantedBytes: Long) {
        val id = "${job.trackId}|instant"
        if (activeTracks.putIfAbsent(id, false) != null) return
        try {
            external.copy(context, job, route, wantedBytes)
        } finally {
            activeTracks.remove(id, false)
        }
    }

    /** Prepares the song of [job], which will play from its [copy] in Google Drive, so no source is asked for it. */
    fun copyFromDrive(context: Context, job: PrefetchJob, copy: DriveCopy, whole: Boolean, net: BackgroundBudget.Conditions) {
        if (whole && runBlocking { SongPlayer.hasCompleteOfflineStream(context, job.song) }) return
        if (activeTracks.putIfAbsent(job.trackId, whole) != null) return
        try {
            val opening = if (copy.lossless) PlaybackCache.LOSSLESS_INTRO_WARM_BYTES else PlaybackCache.INTRO_WARM_BYTES
            drive.keep(context, job, copy, if (whole) WHOLE_SONG else BackgroundBudget.introBytes(net, opening))
        } finally {
            activeTracks.remove(job.trackId, whole)
        }
    }
}
