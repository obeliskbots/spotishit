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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * How many songs a source is asked for at the same time, and how slowly one that refused a song because
 * of too many requests. Such a source serves one song at a time for [slowMs], with a pause of [pauseMs]
 * between them. The pause doubles with each further refusal, up to [longestPauseMs], and becomes half
 * as long after every [CALM_ANSWERS] answers.
 */
data class DownloadPace(
    val songsAtOnce: Int = 2,
    val slowMs: Long = 30 * 60_000L,
    val pauseMs: Long = 5_000L,
    val longestPauseMs: Long = 60_000L,
) {
    companion object {
        const val CALM_ANSWERS = 4
    }
}

/**
 * The songs that stand in line at each source for their download, whichever list they belong to. They
 * are served in the order in which they came, but one that is asked for by itself before those of lists.
 *
 * A source that uses the listener's own account, and one of the app itself, serves one song at a time.
 */
internal class SourceLines(private val registry: ProviderRegistry, private val pace: DownloadPace) {
    private inner class Line(private val places: Int) {
        /** Held by the first song in line until it is let in. */
        val door = Mutex()

        /** Held by the next song of a list, so that only one of them stands at the [door]. */
        val lists = Mutex()

        /** Told whenever a song leaves, and when the source refused one. */
        val left = Channel<Unit>(Channel.CONFLATED)

        /** How often the source refused a song, for those that stand in line. */
        val refusals = MutableStateFlow(0)

        private var inside = 0
        private var letInAtMs = 0L
        private var refusedAtMs: Long? = null
        private var pauseMs = 0L
        private var answers = 0

        @get:Synchronized
        val slow: Boolean get() = refusedAtMs?.let { monotonicMs() - it < pace.slowMs } == true

        @get:Synchronized
        val full: Boolean get() = inside >= if (slow) 1 else places

        /** When the next song may be let in as far as the pause after the last one is concerned. */
        @get:Synchronized
        val pauseEndMs: Long get() = if (slow) letInAtMs + pauseMs else 0L

        /** Whether a song would be let in at once. */
        val free: Boolean get() = !door.isLocked && !full && pauseEndMs <= monotonicMs()

        @Synchronized
        fun letIn() {
            inside++
            letInAtMs = monotonicMs()
        }

        @Synchronized
        fun leave() {
            inside--
            left.trySend(Unit)
        }

        @Synchronized
        fun refused() {
            pauseMs = if (slow) (pauseMs * 2).coerceIn(pace.pauseMs, pace.longestPauseMs) else pace.pauseMs
            refusedAtMs = monotonicMs()
            answers = 0
            refusals.value++
            left.trySend(Unit)
        }

        @Synchronized
        fun answered() {
            if (++answers % DownloadPace.CALM_ANSWERS == 0) pauseMs /= 2
        }

        /**
         * Runs [block] while [place] is held. [standing] is called when another song holds it, and
         * again when the source refuses one meanwhile.
         */
        suspend fun at(place: Mutex, standing: () -> Unit, block: suspend () -> Unit) {
            if (!place.tryLock()) {
                standing()
                waitFor(place, standing)
            }
            try {
                block()
            } finally {
                place.unlock()
            }
        }

        private suspend fun waitFor(place: Mutex, refused: () -> Unit) {
            var held = false
            try {
                coroutineScope {
                    val news = launch { refusals.collect { refused() } }
                    place.lock()
                    held = true
                    news.cancelAndJoin()
                }
            } catch (error: Throwable) {
                if (held) place.unlock()
                throw error
            }
        }
    }

    private val lines = HashMap<String, Line>()

    private fun lineOf(source: ProviderCandidate): Line = synchronized(lines) {
        lines.getOrPut(source.id) {
            val shared = source is ProviderCandidate.External && source.plugin.hostAccounts.isEmpty()
            Line(if (shared) pace.songsAtOnce else 1)
        }
    }

    /** Whether [source] is taken slowly and has no place for a song at the moment, so that others are better asked first. */
    fun congested(source: ProviderCandidate): Boolean = lineOf(source).run { slow && !free }

    /** [source] took no more requests. */
    fun refused(source: ProviderCandidate) = lineOf(source).refused()

    /** [source] gave a file, or said that it has none. */
    fun answered(source: ProviderCandidate) = lineOf(source).answered()

    /**
     * Runs [work] with [source] once the song has its turn there. [standing] is told while it has not:
     * with the time until the source is asked, when that is known, and whether the source is slow. A
     * song that is asked for [alone] stands before those of lists.
     */
    suspend fun <T> inLine(
        source: ProviderCandidate,
        standing: (leftMs: Long?, slow: Boolean) -> Unit,
        alone: Boolean = false,
        work: suspend () -> T,
    ): T {
        val line = lineOf(source)
        var told: Pair<Long?, Boolean>? = null
        fun stands(untilMs: Long?) {
            val now = untilMs to line.slow
            if (now != told) standing(untilMs?.let { it - monotonicMs() }, now.second)
            told = now
        }
        suspend fun getIn() {
            // One that rests is not going to be asked, so nobody waits for a place there.
            while (registry.rateLimitRemainingMs(source.id) <= 0L) {
                val pause = line.pauseEndMs - monotonicMs()
                if (pause > 0L) {
                    stands(line.pauseEndMs)
                    delay(pause)
                } else if (line.full) {
                    stands(null)
                    line.left.receive()
                } else {
                    break
                }
            }
            line.letIn()
        }
        val standsBehind = { stands(null) }
        if (alone) line.at(line.door, standsBehind, ::getIn)
        else line.at(line.lists, standsBehind) { line.at(line.door, standsBehind, ::getIn) }
        try {
            return work()
        } finally {
            line.leave()
        }
    }
}
