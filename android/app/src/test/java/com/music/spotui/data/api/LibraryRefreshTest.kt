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
    fun invalidationReleasesTheSharedResult() = runBlocking {
        val refresh = LibraryRefresh<Int>()
        assertEquals(1, refresh.load("a", false, {}) { 1 })
        assertTrue(refresh.holdsResultForTest())
        // A sign-out does not keep the previous account's library in memory until the next refresh.
        refresh.invalidate()
        assertFalse(refresh.holdsResultForTest())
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
    fun invalidationDuringTheSaveKeepsNothing() = runBlocking {
        // Review L3: an account change while the result is being saved neither returns the
        // result nor keeps it for sharing.
        val refresh = LibraryRefresh<Int>()
        assertNull(refresh.load("a", false, { refresh.invalidate() }) { 1 })
        assertFalse(refresh.holdsResultForTest())
        assertEquals(2, refresh.load("a", false, {}) { 2 })
    }

    @Test
    fun aPlaylistHeadProbeNeverExtendsTheFullRefreshDeadline() {
        val fullRefresh = 1_000L
        val thirtyMinutes = 30 * 60_000L
        assertTrue(ListFreshness.canProbePlaylist(fullRefresh + thirtyMinutes - 1, fullRefresh))
        assertFalse(ListFreshness.canProbePlaylist(fullRefresh + thirtyMinutes, fullRefresh))
        assertFalse(ListFreshness.canProbePlaylist(fullRefresh, 0L))
    }
    @Test
    fun aFewSongsWithoutADurationDoNotForceAFullRead() {
        fun song(n: Int, durationMs: Int, trackId: String = "t$n".padEnd(22, '0')) =
            com.music.spotui.data.entity.SongsModel(n, "s$n", "", "", "", "", spotifyTrackId = trackId, durationMs = durationMs)
        val listed = (1..100).map { song(it, 180_000) }
        assertFalse(ListFreshness.outdatedRows(listed))
        // The catalog sends no duration for a few tracks; reading the list again would not fill them.
        assertFalse(ListFreshness.outdatedRows(listed.take(97) + (98..100).map { song(it, 0) }))
        // A list held from before rows carried durations has none on most rows.
        assertTrue(ListFreshness.outdatedRows((1..100).map { song(it, if (it <= 10) 180_000 else 0) }))
        // Rows without a track id (local files) are not counted.
        assertFalse(ListFreshness.outdatedRows(listOf(song(1, 180_000), song(2, 0, trackId = ""))))
        assertFalse(ListFreshness.outdatedRows(emptyList()))
        // A local file listed before such rows were understood had its length in seconds as its id.
        assertTrue(ListFreshness.outdatedRows(listed + song(101, 0, trackId = "140")))
    }
}
