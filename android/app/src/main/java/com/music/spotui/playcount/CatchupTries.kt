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

package com.music.spotui.playcount

/**
 * Tells plays that Spotify does not play from a Spotify that plays nothing at the moment, for
 * [SpotifyCatchup]. A play that did not start is held against the play only when another play of
 * the same session started. Without that proof the play keeps its tries and goes last in the next
 * session, and the session ends after [RESTS_AFTER] of them.
 */
internal class CatchupTries {
    /** What follows from a play that did not start: whether the try counts, and whether Catchup rests. */
    data class Verdict(val counts: Boolean, val rests: Boolean)

    private var anyStarted = false
    private val unproven = LinkedHashSet<String>()
    private var goLast = emptySet<String>()

    /** A session begins. The plays that failed without proof in the one before go last in it. */
    fun begin() {
        goLast = unproven.toSet()
        unproven.clear()
        anyStarted = false
    }

    /** The play to send next out of [waiting], the oldest first. */
    fun next(waiting: List<String>): String? = waiting.firstOrNull { it !in goLast } ?: waiting.firstOrNull()

    /** A play started. Returns the plays before it that did not, whose tries now count. */
    fun started(): List<String> {
        anyStarted = true
        return unproven.toList().also { unproven.clear() }
    }

    /** The play [id] did not start; [refused] when Spotify's servers failed the request or never answered it. */
    fun notStarted(id: String, refused: Boolean): Verdict {
        if (anyStarted && !refused) return Verdict(counts = true, rests = false)
        unproven += id
        return Verdict(counts = false, rests = refused || unproven.size >= RESTS_AFTER)
    }

    /** The play [id] started and then stopped by itself: it keeps its tries and goes last next time. */
    fun stalled(id: String) {
        unproven += id
    }

    companion object {
        /** How many plays in a row may fail to start before Catchup rests. */
        const val RESTS_AFTER = 2

        /** How long Catchup rests after a session that Spotify did not serve; the last one repeats. */
        val REST_MS = longArrayOf(2, 5, 10, 20, 30, 60, 120).map { it * 60_000L }.toLongArray()

        /** The pauses between questions to a Spotify that does not say whether another device plays. */
        val ANSWER_MS = longArrayOf(1, 2, 5, 10, 15).map { it * 60_000L }.toLongArray()
    }
}
