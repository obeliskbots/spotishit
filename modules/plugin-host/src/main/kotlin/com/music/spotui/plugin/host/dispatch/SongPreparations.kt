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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps an extension from preparing the same song twice at the same time.
 *
 * The song that plays next is hinted to an extension, cached ahead and prepared for the blend, all
 * within a second or two. An extension answers a hint at once and prepares the song afterwards
 * without saying when it is done, and a request for the song that arrives meanwhile makes it look
 * the song up and download it again. So a request that no listener waits for comes after the work
 * that is under way, when the extension already has the song, and a song that is being requested is
 * not hinted.
 *
 * A request a listener waits for comes at once, with one exception. An extension that gives files
 * ([gaveFile]) holds what it prepared, so while it already looks the song up the listener has the
 * song sooner by waiting for that lookup than by starting another one. The wait ends when the
 * lookup does, and at the latest when it has taken longer than usual ([JOIN_MS]). When the lookup
 * ends with an answer that holds for the listener as well, such as a refusal of the song, the
 * extension is not asked again.
 */
internal class SongPreparations(private val clockMs: () -> Long) {
    /** The requests for one song that are under way since [sinceMs]; the first asked for [quality]. */
    private class Running(val sinceMs: Long, val quality: String) {
        var count = 1

        /** The answer to the request that ended last, or null when it had none. */
        val ended = CompletableDeferred<Any?>()
    }

    private val requests = HashMap<String, Running>()
    private val fileGivers = HashSet<String>()

    /** Until when the extension is taken to be preparing a hinted song. */
    private val hints = HashMap<String, Long>()

    /** The extension [pluginId] gave a file for a song. */
    @Synchronized
    fun gaveFile(pluginId: String) {
        fileGivers.add(pluginId)
    }

    /** Whether a request a listener waits for may wait for a running one at [pluginId]. */
    @Synchronized
    fun givesFiles(pluginId: String): Boolean = pluginId in fileGivers

    /**
     * Runs [request] for [song] in [quality]; with [patient] set, after other work on the same song
     * has ended. Otherwise only a running request for that quality is waited for, for a short time
     * and when [joins] agrees; what [settles] makes of its answer is returned unless it is null.
     */
    suspend fun <T : Any> request(
        song: String,
        patient: Boolean,
        quality: String = "",
        joins: () -> Boolean = { false },
        settles: (Any) -> T? = { null },
        request: suspend () -> T,
    ): T {
        if (!patient) awaitRunning(song, quality, joins)?.let(settles)?.let { return it }
        var waited = 0L
        while (!begin(song, quality, anyway = !patient || waited >= LONGEST_WAIT_MS)) {
            delay(STEP_MS)
            waited += STEP_MS
        }
        val answer = try {
            request()
        } catch (ended: Throwable) {
            end(song, null)
            throw ended
        }
        end(song, answer)
        return answer
    }

    private suspend fun awaitRunning(song: String, quality: String, joins: () -> Boolean): Any? {
        val running = synchronized(this) { requests[song] }?.takeIf { it.quality == quality } ?: return null
        val leftMs = (running.sinceMs + JOIN_MS - clockMs()).coerceAtMost(JOIN_MS)
        if (leftMs <= 0L || !joins()) return null
        return withTimeoutOrNull(leftMs) { running.ended.await() }
    }

    /** Takes note that [song] is about to be hinted; false when a request for it is under way. */
    @Synchronized
    fun beginHint(song: String): Boolean {
        if (song in requests) return false
        val now = clockMs()
        if (hints.size >= MAX_HINTS) hints.values.removeAll { it <= now }
        hints[song] = now + LONGEST_WAIT_MS
        return true
    }

    /** The hint for [song] has reached the extension, or was not [delivered]. */
    @Synchronized
    fun endHint(song: String, delivered: Boolean) {
        if (delivered) hints[song] = clockMs() + PREPARING_MS else hints.remove(song)
    }

    @Synchronized
    private fun begin(song: String, quality: String, anyway: Boolean): Boolean {
        val busy = song in requests || (hints[song] ?: 0L) > clockMs()
        if (busy && !anyway) return false
        val running = requests[song]
        if (running != null) running.count++ else requests[song] = Running(clockMs(), quality)
        return true
    }

    @Synchronized
    private fun end(song: String, answer: Any?) {
        val running = requests[song] ?: return
        if (--running.count > 0) return
        requests.remove(song)
        running.ended.complete(answer)
    }

    companion object {
        /** How long an extension usually needs for a hinted song; most answer a request in 1 to 2 s. */
        internal const val PREPARING_MS = 2_500L

        /** The longest a request waits for other work on its song. */
        internal const val LONGEST_WAIT_MS = 5_000L

        /** How old a running lookup may be for a listener to wait for it; most end within 1 to 2 s. */
        internal const val JOIN_MS = 2_000L
        private const val STEP_MS = 100L
        private const val MAX_HINTS = 128
    }
}
