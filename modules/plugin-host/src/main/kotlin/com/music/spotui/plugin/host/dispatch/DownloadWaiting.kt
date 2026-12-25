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

import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry

/** What a download does about a source that takes no requests at the moment, or whose server fails. */
enum class BusySources {
    /** The source is left out, and the others are asked in their usual order. */
    LEFT_OUT,

    /** The better sources come first, and a busy one is named among those that had no file. */
    REPORTED,

    /** As with [REPORTED], and the download waits for a busy source before it asks a lesser one. */
    AWAITED,
}

/** What a download does while it looks for a file of its song. */
sealed interface DownloadStep {
    /**
     * Other songs are on their way from the source that is asked next. [providerId] names it when it is
     * taken slowly, because it refused a song for too many requests a while ago.
     */
    data class InLine(val providerId: String? = null) : DownloadStep

    /** The phone has no connection. The source that was asked meanwhile is asked again once it has one. */
    data object Offline : DownloadStep

    /** The source is asked for the song, for a [lossless] file when the download wants one and the source has such files. */
    data class Asking(val providerId: String, val lossless: Boolean = false) : DownloadStep

    /** The source cannot answer now. It is asked again at [untilMs], in milliseconds since the epoch. */
    data class Waiting(val providerId: String, val untilMs: Long) : DownloadStep

    /** The source gave no file, for the reason in [error]. */
    data class Refused(val providerId: String, val error: PluginHostError) : DownloadStep
}

/**
 * How long downloads wait for a source without an answer: [busyMs] for one that takes no more requests
 * for now and [failingMs] for one that fails. [retryMs] is the pause before a source that named no time
 * is asked again; it doubles each time a busy one refuses again, up to [LONGEST_PAUSES] times its length.
 * A phone without a connection is waited for [offlineMs], which costs nothing meanwhile.
 */
data class DownloadPatienceLimits(
    val busyMs: Long = 10 * 60_000L,
    val failingMs: Long = 90_000L,
    val retryMs: Long = 15_000L,
    val offlineMs: Long = 6 * 60 * 60_000L,
) {
    companion object {
        const val LONGEST_PAUSES = 8
    }
}

/**
 * How long downloads wait for a source that gives no answer about a song: one that takes no more
 * requests for now, or one whose server or process failed.
 *
 * The patience belongs to the source and not to a song. Once a source has been without an answer for
 * its whole patience, the songs after that ask it in passing and go on. An answer of any kind, or half
 * an hour without a request, gives it the full patience again.
 *
 * A song waits for a busy source as long as that answers for others meanwhile, but not after it was
 * refused [MOST_REFUSALS] times itself. For one that only fails it does not wait longer than the patience.
 */
internal class SourcePatience(private val registry: ProviderRegistry, val limits: DownloadPatienceLimits, private val clockMs: () -> Long) {
    /**
     * A source that has given no answer since [sinceMs], at last at [lastMs], and that was [busy] meanwhile
     * or only failed. It has refused the song that was asked for [times] times.
     */
    class Silence(val sinceMs: Long, val lastMs: Long, val busy: Boolean, val times: Int)

    private val silences = HashMap<String, Silence>()

    /** The source [id] gave a file or said that it has none. */
    @Synchronized
    fun answered(id: String) {
        silences.remove(id)
    }

    /**
     * The source [id] gave no answer, because it is [busy] or because it failed. Returns the silence as
     * it counts for the song that was asked for, which met [before] there earlier. The source was not
     * [asked] when it was known to rest.
     */
    @Synchronized
    fun silent(id: String, busy: Boolean, before: Silence?, asked: Boolean): Silence {
        val now = clockMs()
        val times = (before?.times ?: 0) + if (asked) 1 else 0
        fun since(earlier: Silence?) = Silence(earlier?.sinceMs ?: now, now, busy || earlier?.busy == true, times)
        val forAll = since(silences[id]?.takeIf { now - it.lastMs < FORGET_MS })
        silences[id] = forAll
        return if (forAll.busy) forAll else listOf(forAll, since(before)).minBy { it.sinceMs }
    }

    /** Whether a source that has to rest for [restMs] is worth waiting for at all. */
    fun outlasts(restMs: Long): Boolean = restMs <= limits.busyMs

    /** When the source [id] is asked again after its [silence], or null when that is not waited for any longer. */
    fun nextTryMs(id: String, silence: Silence): Long? {
        if (silence.busy && silence.times >= MOST_REFUSALS) return null
        val now = clockMs()
        val end = silence.sinceMs + if (silence.busy) limits.busyMs else limits.failingMs
        val rest = registry.rateLimitRemainingMs(id)
        val next = when {
            rest > 0L -> now + rest + 1L
            silence.busy && now < end -> minOf(now + growingPauseMs(silence.times), end)
            else -> now + limits.retryMs
        }
        return next.takeIf { it <= end }
    }

    /** The pause after a busy source refused for the [times]th time without naming one. */
    private fun growingPauseMs(times: Int): Long =
        limits.retryMs * (1 shl (times - 1).coerceIn(0, 30)).coerceAtMost(DownloadPatienceLimits.LONGEST_PAUSES)

    private companion object {
        const val FORGET_MS = 30 * 60_000L
        const val MOST_REFUSALS = 10
    }
}

/**
 * The [candidates] in groups, for a download that waits for its sources: a group is asked once no
 * source of the one before it has the song. At a lossless [tier] the sources with lossless files come
 * first. YouTube, whose files are the smallest, is asked after all others there; at the other tiers it
 * keeps the place that the listener gave it.
 */
internal fun ProviderRegistry.downloadGroups(candidates: List<ProviderCandidate>, tier: String): List<List<ProviderCandidate>> {
    val groups = if (ProviderDefaults.isLosslessTier(tier) && losslessFirst) {
        val (last, others) = candidates.partition { it.id == ProviderDefaults.YOUTUBE_ID }
        val (lossless, compressed) = others.partition(::returnsLossless)
        listOf(lossless, compressed, last)
    } else {
        val ahead = candidates.takeWhile { it.id != ProviderDefaults.YOUTUBE_ID }
        listOf(ahead, candidates.drop(ahead.size))
    }
    return groups.filter { it.isNotEmpty() }
}
