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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Catchup while Spotify plays nothing: the listens keep their tries, and Catchup rests longer and longer. */
class CatchupTriesTest {
    private val tries = CatchupTries()

    @Test
    fun withoutAStartedPlayNoTryCounts() {
        tries.begin()
        assertEquals(CatchupTries.Verdict(counts = false, rests = false), tries.notStarted("a", refused = false))
        assertEquals("the second in a row ends the session", CatchupTries.Verdict(counts = false, rests = true), tries.notStarted("b", refused = false))
    }

    @Test
    fun aRequestThatTheServersFailedEndsTheSessionAtOnce() {
        tries.begin()
        assertEquals(CatchupTries.Verdict(counts = false, rests = true), tries.notStarted("a", refused = true))
        tries.begin()
        tries.started()
        assertEquals("also after a play that started", CatchupTries.Verdict(counts = false, rests = true), tries.notStarted("b", refused = true))
    }

    @Test
    fun aStartedPlayProvesThatTheOnesBeforeItDoNotPlay() {
        tries.begin()
        tries.notStarted("a", refused = false)
        assertEquals(listOf("a"), tries.started())
        assertEquals(CatchupTries.Verdict(counts = true, rests = false), tries.notStarted("b", refused = false))
        assertEquals("each only once", emptyList<String>(), tries.started())
    }

    @Test
    fun thePlaysThatDidNotStartGoLastNextTime() {
        val waiting = listOf("a", "b", "c")
        tries.begin()
        assertEquals("a", tries.next(waiting))
        tries.notStarted("a", refused = false)
        tries.stalled("b")
        tries.begin()
        assertEquals("c", tries.next(waiting))
        assertEquals("a", tries.next(listOf("a", "b")))
        tries.begin()
        assertEquals("the order is the usual one again", "a", tries.next(waiting))
        assertNull(tries.next(emptyList()))
    }

    /** Ten minutes of an outage, in which each session sends two plays and then rests. */
    @Test
    fun aSpotifyThatPlaysNothingIsAskedLessAndLess() {
        var atMs = 0L
        var sessions = 0
        while (atMs < 600_000L) {
            atMs += CatchupTries.REST_MS[sessions.coerceAtMost(CatchupTries.REST_MS.lastIndex)]
            sessions++
        }
        assertEquals("at 0, 2 and 7 minutes", 3, sessions)
    }
}
