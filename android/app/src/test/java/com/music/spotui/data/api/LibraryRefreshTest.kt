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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRefreshTest {
    @Test
    fun overlappingRefreshesShareOneResultAndFreshnessIsPerAccount() = runBlocking {
        var now = 100L
        var requests = 0
        val refresh = LibraryRefresh<Int> { now }
        val gate = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            refresh.load("a", false, {}) { gate.await(); ++requests }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            refresh.load("a", true, {}) { ++requests }
        }
        gate.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(1, second.await())
        assertEquals(1, refresh.load("a", false, {}) { ++requests })
        assertEquals(2, refresh.load("a", true, {}) { ++requests })
        assertEquals(3, refresh.load("b", false, {}) { ++requests })
        now += LibraryRefresh.FRESHNESS_MS
        assertEquals(4, refresh.load("b", false, {}) { ++requests })
    }

    @Test
    fun invalidationDiscardsAnInFlightResponse() = runBlocking {
        val refresh = LibraryRefresh<Int>()
        assertNull(refresh.load("a", false, { error("Invalidated response was saved") }) {
            refresh.invalidate()
            1
        })
    }

    @Test
    fun aPlaylistHeadProbeNeverExtendsTheFullRefreshDeadline() {
        val fullRefresh = 1_000L
        val thirtyMinutes = 30 * 60_000L
        assertTrue(Api.canProbePlaylist(fullRefresh + thirtyMinutes - 1, fullRefresh))
        assertFalse(Api.canProbePlaylist(fullRefresh + thirtyMinutes, fullRefresh))
        assertFalse(Api.canProbePlaylist(fullRefresh, 0L))
    }
}
