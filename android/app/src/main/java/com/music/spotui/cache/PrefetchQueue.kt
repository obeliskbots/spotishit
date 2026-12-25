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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.tvsync.PhoneStreamClient
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The songs waiting to be cached ahead and the workers that take them, the most urgent first.
 *
 * A song waits at most once in each priority. It is [prepare]d by the regular workers and, when it
 * is about to be played, also by the instant-start workers ([prepareInstant]), so a slow lookup in
 * the first source does not hold its short copy up. Phones with little memory or few cores have
 * one regular worker, and another for the next song.
 */
internal class PrefetchQueue(
    private val context: () -> Context?,
    private val prepare: (Context, PrefetchJob) -> Unit,
    private val prepareInstant: (Context, PrefetchJob) -> Unit,
) {
    private val batchSeq = AtomicLong(0L)
    private val visibleGeneration = AtomicLong(0L)
    private val clearGeneration = AtomicLong(0L)
    private val pending = ConcurrentHashMap<Pair<String, Tier>, PrefetchJob>()
    private val instantPending = ConcurrentHashMap<Pair<String, Tier>, PrefetchJob>()

    private val executor = workers("spotishit-predictive-cache", 2, Thread.MIN_PRIORITY + 1, PriorityBlockingQueue())
    private val nextExecutor = workers("spotishit-predictive-next", 1, Thread.MIN_PRIORITY + 2, LinkedBlockingQueue())
    private val instantExecutor =
        workers("spotishit-predictive-instant", INSTANT_WORKERS, Thread.MIN_PRIORITY + 1, PriorityBlockingQueue())

    /** A count that changes when the waiting songs are dropped. Work begun before ends when it notices. */
    val generation: Long get() = clearGeneration.get()

    /** The number of songs waiting for a regular worker. */
    val size: Int get() = pending.size

    /** Leaves one regular worker, for phones with little memory or few cores. */
    fun useOneWorker() {
        executor.corePoolSize = 1
        executor.maximumPoolSize = 1
    }

    /** The number of a new offer; see [PrefetchJob.batch]. */
    fun nextBatch(): Long = batchSeq.incrementAndGet()

    /** The number of a new report of the songs on screen; those of earlier ones are out of date. */
    fun nextVisibleGeneration(): Long = visibleGeneration.incrementAndGet()

    /**
     * Adds [song] to the waiting ones. Returns false when it waits already or cannot be cached here.
     */
    fun offer(song: SongsModel, tier: Tier, wholeSong: Boolean, batch: Long, index: Int, visibleGen: Long = 0L): Boolean {
        // While the TV can reach its paired phone, the phone resolves and caches songs; the TV
        // does not ask its own extensions ahead of time.
        if (BuildConfig.IS_TV && context()?.let { PhoneStreamClient.available(it) } == true) return false
        if (song.spotifyTrackId.length != 22 || song.url.isBlank()) return false
        // On the TV build only the next track is cached whole; other songs get their intro.
        val whole = wholeSong && (!BuildConfig.IS_TV || tier == Tier.NEXT)
        val job = PrefetchJob(song, tier, whole, batch, index, visibleGen)
        // Keep the playlist sweep queued when the same track is offered by the viewport.
        if (!claim(pending, job)) return false
        val lowEnd = context()?.let { BackgroundBudget.lowEndDevice(it) } == true
        if (PrefetchPlan.wantsInstantCopy(job, lowEnd) && claim(instantPending, job)) {
            run(instantExecutor, Turn(job, instantPending, prepareInstant))
        }
        return run(if (lowEnd && tier == Tier.NEXT) nextExecutor else executor, Turn(job, pending, prepare))
    }

    /** Takes the place of [job] among the [waiting] ones, which a newer report of the screen may renew. */
    private fun claim(waiting: ConcurrentHashMap<Pair<String, Tier>, PrefetchJob>, job: PrefetchJob): Boolean =
        waiting.compute(job.key) { _, existing ->
            if (existing == null || (job.tier == Tier.VISIBLE && existing.visibleGen < job.visibleGen)) job else existing
        } === job

    private fun run(workers: ThreadPoolExecutor, turn: Turn): Boolean =
        runCatching {
            workers.execute(turn)
            true
        }.onFailure { turn.leave() }.getOrDefault(false)

    /** True while [job] waits or is prepared and no newer offer of its song took its place. */
    fun holds(job: PrefetchJob): Boolean = pending[job.key] === job

    /** The same as [holds] for the instant-start copy. */
    fun holdsInstant(job: PrefetchJob): Boolean = instantPending[job.key] === job

    /** True for a song of an earlier report of the screen. */
    fun isStale(job: PrefetchJob): Boolean = job.tier == Tier.VISIBLE && job.visibleGen < visibleGeneration.get()

    /** True while songs the listener is about to hear wait: the queue, the rows on screen or an opened page. */
    fun hasNearSongs(): Boolean = pending.keys.any { it.second <= Tier.CONTEXT }

    /** Drops every waiting song. */
    fun clear() {
        clearGeneration.incrementAndGet()
        executor.queue.clear()
        nextExecutor.queue.clear()
        instantExecutor.queue.clear()
        pending.clear()
        instantPending.clear()
    }

    /** The turn of [job] on a worker, for as long as it is still among the [waiting] ones. */
    private inner class Turn(
        private val job: PrefetchJob,
        private val waiting: ConcurrentHashMap<Pair<String, Tier>, PrefetchJob>,
        private val work: (Context, PrefetchJob) -> Unit,
    ) : Runnable, Comparable<Turn> {
        override fun run() {
            if (waiting[job.key] !== job) return
            try {
                // Without a context the cache has not started yet; the song can be offered again.
                context()?.let { work(it, job) }
            } finally {
                leave()
            }
        }

        fun leave() {
            waiting.remove(job.key, job)
        }

        override fun compareTo(other: Turn): Int = job.compareTo(other.job)
    }

    private companion object {
        /** Workers that prepare instant-start copies, independent of the regular cache workers. */
        const val INSTANT_WORKERS = 2

        fun workers(name: String, count: Int, threadPriority: Int, queue: BlockingQueue<Runnable>) =
            ThreadPoolExecutor(count, count, 30L, TimeUnit.SECONDS, queue) { task ->
                Thread(task, name).apply { isDaemon = true; priority = threadPriority }
            }.apply { allowCoreThreadTimeOut(true) }
    }
}
