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

package com.music.spotui.data.api

import com.music.spotui.threads.Workers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Shares one catalog request between callers that ask for the same data at about the same time,
 * for example the start-up warm-up and the Home screen. A caller that arrives while a request for
 * the same key (an account, a song) is running waits for it instead of sending another, and a successful result is
 * reused for [reuseMs] after it arrived. Failures are not reused. [invalidate] (account data
 * cleared) stops sharing every earlier request.
 *
 * A successful result is released [reuseMs] after it arrived (through [expire]), so the raw
 * response is not kept in memory until the next request. A caller that asks for a refresh
 * passes `force`, which never reuses a finished result; it still joins a request that is
 * running, because that answer arrives after the refresh was asked for.
 */
internal class SharedFetch<T>(
    private val reuseMs: Long = REUSE_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val expire: (delayMs: Long, action: () -> Unit) -> Unit = ::scheduleExpiry,
) {
    private class Entry<T>(val id: Long, val key: String, val generation: Long) {
        val result = CompletableDeferred<Result<T>>()
        @Volatile var finishedAt = Long.MIN_VALUE
    }

    private val lock = Any()
    private val generation = AtomicLong()
    private var entry: Entry<T>? = null
    /** Numbers the entries; guarded by [lock]. The expiry task names an entry by this number only. */
    private var entryCounter = 0L

    fun invalidate() {
        generation.incrementAndGet()
        synchronized(lock) { entry = null }
    }

    /**
     * The result of [fetch] for [key], shared with concurrent and recent callers. With
     * [force], a finished result is not reused.
     */
    suspend fun load(key: String, force: Boolean = false, fetch: suspend () -> Result<T>): Result<T> {
        repeat(2) {
            val epoch = generation.get()
            var owner = false
            val mine = synchronized(lock) {
                val current = entry
                val reusable = current != null && current.key == key && current.generation == epoch &&
                    (!current.result.isCompleted || (!force && clockMs() - current.finishedAt < reuseMs))
                if (reusable) {
                    current!!
                } else {
                    owner = true
                    Entry<T>(++entryCounter, key, epoch).also { entry = it }
                }
            }
            if (!owner) {
                val shared = mine.result.await()
                // The caller that sent the request was cancelled: send it again.
                if (shared.exceptionOrNull() is CancellationException) return@repeat
                return shared
            }
            val result = try {
                fetch()
            } catch (cancelled: CancellationException) {
                forget(mine)
                mine.result.complete(Result.failure(cancelled))
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            mine.finishedAt = clockMs()
            // A result that is no longer shared (a failure, or a request [invalidate] ended) is
            // released now; only a shared result waits for its reuse time to end.
            if (result.isFailure) {
                forget(mine)
            } else if (synchronized(lock) { entry === mine }) {
                // The task holds the entry's number, not the entry, so an entry that
                // [invalidate] or a newer request replaced is released at once even while the
                // task waits.
                val id = mine.id
                expire(reuseMs) { forget(id) }
            }
            mine.result.complete(result)
            return result
        }
        return fetch()
    }

    private fun forget(done: Entry<T>) {
        synchronized(lock) { if (entry === done) entry = null }
    }

    private fun forget(id: Long) {
        synchronized(lock) { if (entry?.id == id) entry = null }
    }

    /** True while a finished or running request is held; for tests. */
    internal fun holdsEntryForTest(): Boolean = synchronized(lock) { entry != null }

    companion object {
        /** How long a result is reused; long enough for callers started together, short enough to stay fresh. */
        const val REUSE_MS = 15_000L

        /** Releases finished results once their reuse time is over. */
        private val expiry = Workers.timer("spotishit-shared-fetch")

        private fun scheduleExpiry(delayMs: Long, action: () -> Unit) {
            runCatching { expiry.schedule(Runnable { action() }, delayMs, TimeUnit.MILLISECONDS) }
        }
    }
}
