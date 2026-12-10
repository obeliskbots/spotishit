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

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** Shares one successful library refresh across callers using the same account. */
internal class LibraryRefresh<T>(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Snapshot<T>(val account: String, val generation: Long, val finishedAt: Long, val value: T)

    private val mutex = Mutex()
    private val generation = AtomicLong()
    @Volatile private var completed: Snapshot<T>? = null

    fun invalidate() {
        generation.incrementAndGet()
    }

    suspend fun load(account: String, force: Boolean, save: (T) -> Unit, fetch: suspend () -> T?): T? {
        val observed = completed
        return mutex.withLock {
            val epoch = generation.get()
            val previous = completed
            if (previous != null && previous.account == account && previous.generation == epoch &&
                (previous !== observed || (!force && clockMs() - previous.finishedAt < FRESHNESS_MS))
            ) return@withLock previous.value

            val value = fetch() ?: return@withLock null
            if (epoch != generation.get()) return@withLock null
            save(value)
            completed = Snapshot(account, epoch, clockMs(), value)
            value
        }
    }

    companion object {
        const val FRESHNESS_MS = 5 * 60_000L
    }
}
