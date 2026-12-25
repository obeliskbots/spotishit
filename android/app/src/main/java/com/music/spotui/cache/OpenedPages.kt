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
import android.os.SystemClock
import com.music.spotui.BuildConfig
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.tvsync.PhoneStreamClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Records the playlists, albums and pages the listener opens and caches their first songs ahead. */
internal class OpenedPages(
    private val queue: PrefetchQueue,
    private val library: LibraryPass,
    private val timer: ScheduledExecutorService,
) {
    /** When each page last reported its songs. */
    private val contextOffers = ConcurrentHashMap<String, Long>()

    /** The passes that wait for the rest of a page. */
    private val contextTrailing = ConcurrentHashMap<String, ScheduledFuture<*>>()

    /** The page [contextId] shows [songs] in screen order. */
    fun opened(context: Context, contextId: String, songs: List<SongsModel>) {
        // A list that loads page by page reports each longer version. The first report is
        // handled at once; later ones within CONTEXT_COALESCE_MS are combined into a single pass
        // over the newest list, so earlier rows are not offered again for every page.
        val now = SystemClock.elapsedRealtime()
        val last = contextOffers[contextId]
        if (last == null || now - last >= CONTEXT_COALESCE_MS) {
            if (contextOffers.size > 64) contextOffers.clear()
            contextOffers[contextId] = now
            handle(context, contextId, songs, queue.generation, ListeningSignals.historyEpoch())
            return
        }
        contextTrailing.remove(contextId)?.cancel(false)
        val app = context.applicationContext
        // The delayed pass belongs to the cache state it was scheduled in: when the waiting songs
        // are dropped before it, the visit is still recorded but nothing is cached ahead. When the
        // listening history was cleared before it, the visit is not recorded either.
        val generation = queue.generation
        val history = ListeningSignals.historyEpoch()
        contextTrailing[contextId] = timer.schedule({
            contextTrailing.remove(contextId)
            contextOffers[contextId] = SystemClock.elapsedRealtime()
            runCatching { handle(app, contextId, songs, generation, history) }
        }, CONTEXT_TRAILING_MS, TimeUnit.MILLISECONDS)
        contextOffers[contextId] = now
    }

    private fun handle(context: Context, contextId: String, songs: List<SongsModel>, generation: Long, history: Long) {
        // Scheduled before the listening history was cleared: the visit belongs to the history
        // that was removed, so it is not recorded again.
        if (history != ListeningSignals.historyEpoch()) return
        val dropped = generation != queue.generation
        if (BuildConfig.IS_TV && !dropped) PhoneStreamClient.hint(context, "context", songs.take(30), contextId)
        ListeningSignals.initialize(context.applicationContext)
        // The songs and the visit are recorded together, so the history is trimmed only after
        // the visit counts towards the songs it showed.
        val visited = ListeningSignals.rememberContextOpened(contextId, songs) >= 0.5
        if (dropped || !PrefetchPlan.enabled(context)) return
        val conditions = BackgroundBudget.conditions(context)
        if (!BackgroundBudget.allows(conditions, BackgroundBudget.Work.CONTEXT)) return
        val liked = contextId == "liked"
        val playlist = (liked || contextId.startsWith("playlist:")) && !BuildConfig.IS_TV
        val introCount = if (playlist) {
            PrefetchPlan.playlistIntroCount(conditions, songs.size, visited || liked, CacheSettings.songBudgetBytes(context))
        } else {
            BackgroundBudget.visibleRows(conditions, if (ListeningSignals.contextVisits(contextId) >= 2.5) 30 else 8)
        }
        val batch = queue.nextBatch()
        if (generation != queue.generation) return
        timer.execute {
            val candidates = songs.cacheable()
            if (liked) PlaybackCache.retainLikedIntros(candidates)
            val count = minOf(introCount, candidates.size)
            // Of an album or another page, every row that is prepared is as urgent as the first.
            val head = when {
                !playlist -> count
                conditions.unmetered && !conditions.saving && !conditions.lowEnd -> 16
                else -> PrefetchPlan.PLAYLIST_HEAD_ROWS
            }
            library.offerIntros(candidates, count, batch, generation, head)
        }
    }

    private companion object {
        // Longer than the time between two rounds of playlist pages, so the pass runs once at the end.
        const val CONTEXT_COALESCE_MS = 3_000L
        const val CONTEXT_TRAILING_MS = 2_500L
    }
}
