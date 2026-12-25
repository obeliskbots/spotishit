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
import android.util.Log
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.di.SongPlayer
import com.music.spotui.drive.DrivePlayback
import com.music.spotui.update.NetworkNotice
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking

/** Prepares one waiting song: checks that it is still wanted and not on the phone yet, and has it copied. */
internal class PrefetchWorker(
    private val queue: PrefetchQueue,
    private val copies: SongCopies,
    private val listener: ListenerTurn,
) {
    private val wholeSongRunning = AtomicInteger(0)

    /** Caches the song of [job]. Runs on a regular worker of the [queue]. */
    fun prepare(context: Context, job: PrefetchJob) {
        try {
            if (!PrefetchPlan.enabled(context) || NetworkNotice.isOffline(context)) return
            if (job.isSpeculative && NetworkNotice.isPoorOrOffline(context)) return
            // Conditions may have changed since the job was queued (screen off, charger removed).
            val net = BackgroundBudget.conditions(context)
            val allowed = if (job.tier == Tier.LIBRARY) {
                PrefetchPlan.allowsLibraryPass(net)
            } else {
                BackgroundBudget.allows(net, PrefetchPlan.workOf(job.tier))
            }
            if (!allowed || queue.isStale(job)) return
            if ((job.tier == Tier.CONTEXT || job.tier == Tier.VISIBLE) && isBeyondRows(job, net)) return
            if (PrefetchPlan.canPrioritizeForegroundCache(net) && !job.isSpeculative) {
                listener.waitForTapStart()
            } else {
                listener.waitForInteractive()
            }
            if (queue.isStale(job) || !queue.holds(job)) return
            if (isOnPhone(context, job, net)) return
            val whole = PrefetchPlan.wantsWholeSong(job.wholeSong, job.tier, net, CacheSettings.cellularFullTracks(context))
            val inDrive = DrivePlayback.ahead(context, job.song)
            if (inDrive != null) {
                copies.copyFromDrive(context, job, inDrive, whole, net)
                return
            }
            val search = RouteSearch(context, job.song, job.tier)
            val route = search.find() ?: run {
                if (!search.isOrdinary) job.log("unrouted (${search.reason})")
                return
            }
            if (whole && takeWholeSlot(job)) {
                try {
                    copies.copy(context, job, route, WHOLE_SONG)
                } finally {
                    wholeSongRunning.decrementAndGet()
                }
            } else {
                val bytes = PrefetchPlan.introBytes(job, lossless = route is PrefetchRoute.Orpheon)
                copies.copy(context, job, route, BackgroundBudget.introBytes(net, bytes))
            }
        } catch (error: Throwable) {
            Log.i(PREFETCH_TAG, "predictive cache ${job.tier} '${job.song.title}' failed: ${error.javaClass.simpleName} ${error.message}")
        }
    }

    /**
     * Caches an instant-start intro of the song of [job] from the external extension that follows
     * an uncached in-process extension in the Playback order. Does nothing when the first source
     * already has a checked stream or cached intro, or when no such external extension exists.
     * Runs on an instant-start worker of the [queue].
     */
    fun prepareInstant(context: Context, job: PrefetchJob) {
        try {
            if (!PrefetchPlan.enabled(context) || NetworkNotice.isOffline(context)) return
            val net = BackgroundBudget.conditions(context)
            if (!BackgroundBudget.allows(net, PrefetchPlan.workOf(job.tier))) return
            if ((job.tier == Tier.CONTEXT && isBeyondRows(job, net)) || queue.isStale(job)) return
            listener.waitForTapStart()
            if (queue.isStale(job) || !queue.holdsInstant(job)) return
            if (copies.playsWithoutSource(context, job.song)) return
            val route = InstantRoute.find(context, job.song, job.tier) ?: return
            copies.copyInstant(context, job, route, BackgroundBudget.introBytes(net, PrefetchPlan.INSTANT_INTRO_BYTES))
        } catch (error: Throwable) {
            Log.i(PREFETCH_TAG, "instant copy ${job.tier} '${job.song.title}' failed: ${error.javaClass.simpleName} ${error.message}")
        }
    }

    /** Whether the row of [job] lies below those that are prepared under the conditions [net]. */
    private fun isBeyondRows(job: PrefetchJob, net: BackgroundBudget.Conditions): Boolean =
        job.index >= BackgroundBudget.visibleRows(net, Int.MAX_VALUE)

    /** Whether the song of [job] plays from the phone already. */
    private fun isOnPhone(context: Context, job: PrefetchJob, net: BackgroundBudget.Conditions): Boolean {
        if (copies.isDownload(context, job.song)) {
            job.log("downloaded")
            return true
        }
        if (copies.hasDirectCopy(context, job.song)) return true
        // With Data saver on, a whole copy of any quality plays before a new download.
        return net.dataSaver && runBlocking { SongPlayer.hasCompleteOfflineStream(context, job.song) }
    }

    /**
     * Whether the song of [job] can be copied to its end now: always the next song, and one of the
     * others at a time. The copy then counts in [wholeSongRunning] until it ends.
     */
    private fun takeWholeSlot(job: PrefetchJob): Boolean {
        if (job.tier != Tier.NEXT) return wholeSongRunning.compareAndSet(0, 1)
        wholeSongRunning.incrementAndGet()
        return true
    }
}
