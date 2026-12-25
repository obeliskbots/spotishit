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

package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderRegistry
import kotlinx.coroutines.delay

/**
 * Spaces out the background requests (prefetch, the predictive cache, standby) to each extension,
 * so that the songs prepared for a whole screen do not reach a source as a burst. Any thread may
 * ask; the turns are guarded by their own lock.
 */
internal class BackgroundTurns(private val registry: ProviderRegistry, private val memory: SourceMemory) {

    /** See [PluginDispatcher.backgroundSpacingMs]. */
    @Volatile
    var spacingMs: Long = 0L

    /** When each extension may next be asked by background work, on [monotonicMs]. */
    private val turns = HashMap<String, Long>()

    /**
     * Orders the lossless sources of [ordered] for one background request by how soon each may
     * be asked again ([spacingMs]), keeping the listener's order among sources that are
     * equally free and leaving every other source in its place. Prefetch and cache warming then
     * go to whichever lossless source is free, so the work is shared among them and no single
     * source receives every request.
     */
    fun spreadAcrossLosslessSources(ordered: List<ProviderCandidate>): List<ProviderCandidate> {
        val slots = ordered.indices.filter { isExtensionCandidate(ordered[it]) && registry.returnsLossless(ordered[it]) }
        if (slots.size < 2) return ordered
        val now = monotonicMs()
        val byFreeTurn = slots.map { ordered[it] }.withIndex()
            .sortedWith(compareBy<IndexedValue<ProviderCandidate>>({ waitMs(it.value.id, now) }, { it.index }))
            .map { it.value }
        val out = ordered.toMutableList()
        slots.forEachIndexed { i, slot -> out[slot] = byFreeTurn[i] }
        return out
    }

    /** How long background work must still wait before it may ask [providerId], at [now]. */
    private fun waitMs(providerId: String, now: Long): Long {
        val turn = synchronized(turns) { turns[providerId] } ?: 0L
        val hold = memory.backgroundHoldEndMs(providerId)
        return (maxOf(turn, hold) - now).coerceAtLeast(0L)
    }

    /** The spacing of background requests to [providerId] (see [spacingMs]). */
    private fun spacingFor(providerId: String): Long {
        val spacing = spacingMs
        if (spacing <= 0L) return 0L
        return if (registry.reportedRateLimitWithin(providerId, RATE_LIMITED_SPACING_WINDOW_MS)) spacing * 4 else spacing
    }

    /**
     * Waits until background work may ask [providerId] again and takes that turn. Waiting callers
     * reserve nothing, so a caller that is cancelled while it waits does not push the others back.
     *
     * The song that plays next ([playsNext]) takes its turn at once, and the request after it waits
     * longer instead, so their number stays the same. An extension that reported a rate limit
     * lately is asked for this song in turn as well.
     */
    suspend fun awaitTurn(providerId: String, playsNext: Boolean = false) {
        val spacing = spacingFor(providerId)
        if (spacing <= 0L) return
        val atOnce = playsNext && spacing == spacingMs
        while (true) {
            val leftMs = synchronized(turns) {
                val now = monotonicMs()
                val next = turns[providerId]
                if (atOnce || next == null || now >= next) {
                    turns[providerId] = minOf(maxOf(turns[providerId] ?: now, now) + spacing, now + 2 * spacing)
                    0L
                } else {
                    next - now
                }
            }
            if (leftMs <= 0L) return
            delay(leftMs)
        }
    }

    /** Holds the next background request to [providerId] back by one spacing after a tap asked it. */
    fun noteForegroundRequest(providerId: String) {
        val spacing = spacingFor(providerId)
        if (spacing <= 0L) return
        synchronized(turns) {
            val after = monotonicMs() + spacing
            turns[providerId] = maxOf(turns[providerId] ?: after, after)
        }
    }

    private companion object {
        /** A rate limit reported within this time makes background requests four times sparser. */
        const val RATE_LIMITED_SPACING_WINDOW_MS = 60L * 60L * 1000L
    }
}
