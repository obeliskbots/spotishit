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

package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the rules for recently confirmed like changes: which songs a Liked Songs
 * snapshot, a library page or the final list may show after Spotify has confirmed
 * a removal or an addition.
 */
class ConfirmedLikeRulesTest {

    private val now = 1_000_000L

    private fun removal(id: String, at: Long = now) = ConfirmedLike(id, "track-$id", saved = false, at = at)

    private fun addition(id: String, at: Long = now) = ConfirmedLike(id, "track-$id", saved = true, at = at)

    private fun confirmed(vararg entries: ConfirmedLike): Map<String, ConfirmedLike> =
        entries.associateBy { it.songId }

    @Test
    fun confirmedRemovalHidesSongThatFreshPageStillContains() {
        // A page requested before the removal still lists "b".
        val result = ConfirmedLikeRules.applyFresh(listOf("c", "b", "a"), null, confirmed(removal("b"))) { it }
        assertEquals(listOf("c", "a"), result)
    }

    @Test
    fun confirmedRemovalIsNotUndoneByAnOlderCachedSnapshot() {
        // The snapshot predates the unlike and still holds "b" at the top.
        val cached = listOf("b", "c", "a")
        val fresh = listOf("c", "a")
        val result = ConfirmedLikeRules.applyFresh(fresh, cached, confirmed(removal("b"))) { it }
        assertEquals(listOf("c", "a"), result)
    }

    @Test
    fun snapshotIsFilteredByConfirmedRemoval() {
        val cached = listOf("b", "c", "a")
        val result = ConfirmedLikeRules.applyCached(cached, confirmed(removal("b"))) { it }
        assertEquals(listOf("c", "a"), result)
    }

    @Test
    fun snapshotAfterConfirmedRemovalDoesNotResurrectTheSong() {
        // The removal is written into the snapshot when it is confirmed, so a later
        // read of that snapshot no longer holds the song, and the tombstone covers an
        // older copy that is still in memory.
        val snapshotOnDisk = listOf("c", "a")
        val olderCopy = listOf("b", "c", "a")
        val tombstones = confirmed(removal("b"))
        assertEquals(listOf("c", "a"), ConfirmedLikeRules.applyCached(snapshotOnDisk, tombstones) { it })
        assertEquals(listOf("c", "a"), ConfirmedLikeRules.applyCached(olderCopy, tombstones) { it })
        assertEquals(listOf("c", "a"), ConfirmedLikeRules.applyFresh(olderCopy, olderCopy, tombstones) { it })
    }

    @Test
    fun confirmedAdditionMissingFromFreshListIsRestoredFromCacheAtTop() {
        val cached = listOf("n", "c", "a")
        val fresh = listOf("c", "a")
        val result = ConfirmedLikeRules.applyFresh(fresh, cached, confirmed(addition("n"))) { it }
        assertEquals(listOf("n", "c", "a"), result)
    }

    @Test
    fun confirmedAdditionIsNotDuplicatedWhenFreshListHasIt() {
        val cached = listOf("n", "c")
        val fresh = listOf("n", "c")
        val result = ConfirmedLikeRules.applyFresh(fresh, cached, confirmed(addition("n"))) { it }
        assertEquals(listOf("n", "c"), result)
    }

    @Test
    fun confirmedAdditionWithoutCachedCopyCannotBeRestored() {
        val result = ConfirmedLikeRules.applyFresh(listOf("c"), null, confirmed(addition("n"))) { it }
        assertEquals(listOf("c"), result)
    }

    @Test
    fun mergeWithoutConfirmedChangesReturnsFreshUnchanged() {
        val fresh = listOf("c", "a")
        val result = ConfirmedLikeRules.applyFresh(fresh, listOf("x"), emptyMap()) { it }
        assertEquals(fresh, result)
    }

    @Test
    fun removalIsDroppedOnceFreshListNoLongerHasSong() {
        val entries = confirmed(removal("b"))
        assertTrue(ConfirmedLikeRules.confirmed(entries, freshIds = setOf("c", "a")).contains("b"))
        assertFalse(ConfirmedLikeRules.confirmed(entries, freshIds = setOf("b", "c")).contains("b"))
    }

    @Test
    fun additionIsDroppedOnceFreshListHasSong() {
        val entries = confirmed(addition("n"))
        assertTrue(ConfirmedLikeRules.confirmed(entries, freshIds = setOf("n")).contains("n"))
        assertFalse(ConfirmedLikeRules.confirmed(entries, freshIds = setOf("c")).contains("n"))
    }

    @Test
    fun entriesOlderThanExpiryAreDropped() {
        val entries = confirmed(
            removal("fresh", at = now),
            removal("old", at = now - ConfirmedLikeRules.EXPIRY_MS - 1),
        )
        val live = ConfirmedLikeRules.live(entries, now)
        assertEquals(setOf("fresh"), live.keys)
    }

    @Test
    fun expiryWindowIsFiveMinutes() {
        assertEquals(5L * 60L * 1000L, ConfirmedLikeRules.EXPIRY_MS)
    }

    @Test
    fun encodeAndDecodeRoundTrip() {
        val entries = confirmed(removal("b", at = 42L), addition("n", at = 7L))
        val decoded = ConfirmedLikeRules.decode(ConfirmedLikeRules.encode(entries))
        assertEquals(entries, decoded)
    }

    @Test
    fun decodeSkipsMalformedLines() {
        val text = listOf(
            "b\ttrack-b\t0\t42",
            "bad line",
            "x\ttrack-x\t2\t5",
            "y\ttrack-y\t1\tnot-a-number",
            "\ttrack-z\t1\t5",
        ).joinToString("\n")
        val decoded = ConfirmedLikeRules.decode(text)
        assertEquals(setOf("b"), decoded.keys)
        assertFalse(decoded.getValue("b").saved)
    }

    @Test
    fun decodeOfNullOrEmptyIsEmpty() {
        assertTrue(ConfirmedLikeRules.decode(null).isEmpty())
        assertTrue(ConfirmedLikeRules.decode("").isEmpty())
    }
}
