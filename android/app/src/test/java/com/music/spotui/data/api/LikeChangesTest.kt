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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the confirm-first like flow. Each test records what the flow applied, what
 * it persisted and how often the failure notice was shown.
 */
class LikeChangesTest {

    /** What one flow run did. */
    private class Record {
        val persisted = mutableListOf<Triple<String, String, Boolean>>()
        val applied = mutableListOf<Pair<String, Boolean>>()
        var unavailable = 0
        var sent = 0
    }

    /** Builds a flow whose remote answer is [remote]. Callbacks run inline, as on the main thread. */
    private fun flow(
        pending: MutableMap<String, Boolean>,
        record: Record,
        timeoutMs: Long = 5_000L,
        remote: suspend (String, Boolean) -> Boolean,
    ) = LikeChanges(
        scope = CoroutineScope(Dispatchers.Default),
        timeoutMs = timeoutMs,
        pending = pending,
        remote = { track, state ->
            record.sent++
            remote(track, state)
        },
        persist = { song, track, state -> record.persisted += Triple(song, track, state) },
        onMain = { block -> block() },
        apply = { song, state -> record.applied += song to state },
        unavailable = { record.unavailable++ },
    )

    /** Starts a change and waits for its completion. Returns the value passed to onDone. */
    private fun LikeChanges.runChange(songId: String, trackId: String, liked: Boolean): Boolean {
        val done = CompletableDeferred<Boolean>()
        check(start(songId, trackId, liked) { done.complete(it) }) { "change was not started" }
        return runBlocking { withTimeout(5_000L) { done.await() } }
    }

    @Test
    fun confirmedUnlikeRemovesIt() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val result = flow(pending, record) { _, _ -> true }.runChange("42", "trackA", liked = false)

        assertTrue(result)
        assertEquals(listOf("42" to false), record.applied)
        assertEquals(listOf(Triple("42", "trackA", false)), record.persisted)
        assertEquals(0, record.unavailable)
        assertFalse(pending.containsKey("42"))
    }

    @Test
    fun failedUnlikeLeavesItAndShowsMessage() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val result = flow(pending, record) { _, _ -> false }.runChange("42", "trackA", liked = false)

        assertFalse(result)
        assertTrue(record.applied.isEmpty())
        assertTrue(record.persisted.isEmpty())
        assertEquals(1, record.unavailable)
        assertFalse(pending.containsKey("42"))
    }

    @Test
    fun timedOutUnlikeLeavesItAndShowsMessage() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val slow = flow(pending, record, timeoutMs = 50L) { _, _ ->
            delay(60_000L)
            true
        }
        val result = slow.runChange("42", "trackA", liked = false)

        assertFalse(result)
        assertTrue(record.applied.isEmpty())
        assertTrue(record.persisted.isEmpty())
        assertEquals(1, record.unavailable)
        assertFalse(pending.containsKey("42"))
    }

    @Test
    fun pendingStateIgnoresRepeatedTaps() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val gate = CompletableDeferred<Unit>()
        val changes = flow(pending, record) { _, _ ->
            gate.await()
            true
        }
        val done = CompletableDeferred<Boolean>()

        assertTrue(changes.start("42", "trackA", false) { done.complete(it) })
        assertEquals(false, pending["42"])
        // Repeated taps while the first change is waiting are ignored and send nothing.
        assertFalse(changes.start("42", "trackA", false) { })
        assertFalse(changes.start("42", "trackA", false) { })
        assertEquals(1, record.sent)
        assertTrue(record.applied.isEmpty())

        gate.complete(Unit)
        assertTrue(runBlocking { withTimeout(5_000L) { done.await() } })
        assertEquals(listOf("42" to false), record.applied)
        assertEquals(1, record.sent)
        assertFalse(pending.containsKey("42"))
    }

    @Test
    fun confirmedLikeAddsIt() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val result = flow(pending, record) { _, _ -> true }.runChange("43", "trackB", liked = true)

        assertTrue(result)
        assertEquals(listOf("43" to true), record.applied)
        assertEquals(listOf(Triple("43", "trackB", true)), record.persisted)
        assertEquals(0, record.unavailable)
    }

    @Test
    fun unlikeSendsARemovalRequestAndAppliesItOnlyAfterConfirmation() {
        val sentStates = mutableListOf<Boolean>()
        val pending = HashMap<String, Boolean>()
        val record = Record()
        val changes = flow(pending, record) { _, state ->
            sentStates += state
            true
        }
        changes.runChange("42", "trackA", liked = false)

        assertEquals(listOf(false), sentStates)
        assertEquals(listOf("42" to false), record.applied)
    }

    @Test
    fun blankTrackIdSendsNothingAndShowsMessage() {
        val pending = HashMap<String, Boolean>()
        val record = Record()
        var done: Boolean? = null
        val started = flow(pending, record) { _, _ -> true }.start("42", "", liked = true) { done = it }

        assertFalse(started)
        assertEquals(0, record.sent)
        assertEquals(1, record.unavailable)
        assertEquals(false, done)
        assertTrue(pending.isEmpty())
    }
}
