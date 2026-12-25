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
package com.music.spotui.cache

import android.app.Application
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks which rows of a playlist are offered, and how a phone with little memory gets through a long one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryPassTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private val prepared = Collections.synchronizedList(ArrayList<PrefetchJob>())
    private val queue = PrefetchQueue({ app }, { _, job -> prepared += job }, { _, _ -> })
    private val pass = ListenerTurn().let { listener ->
        LibraryPass(queue, LicenceLane(queue, SongCopies(queue, listener, CacheWrites()), listener))
    }

    @After
    fun tearDown() = queue.clear()

    private fun songs(count: Int) =
        (0 until count).map { SongsModel(it, "Song $it", "Album", "Artist", "", "spotify:track:$it", "song$it".padEnd(22, 'x')) }

    /** The rows prepared in [tier] since the last call, in the order of the list. */
    private fun rows(tier: Tier): List<Int> {
        val end = System.nanoTime() + 30_000_000_000L
        while (queue.size > 0 && System.nanoTime() < end) Thread.sleep(2)
        return prepared.filter { it.tier == tier }.map { it.song.id }.sorted().also { prepared.removeAll { it.tier == tier } }
    }

    @Test
    fun aLongListIsOfferedInPartsOneAfterAnother() {
        val list = songs(100)
        fun next() = pass.offerSlice("liked", list, count = 100, budget = 40, batch = queue.nextBatch(), generation = queue.generation)

        val parts = (1..6).map {
            next()
            assertEquals("the first rows come with every part", (0..23).toList(), rows(Tier.CONTEXT))
            rows(Tier.LIBRARY)
        }

        val expected = listOf(24..39, 40..55, 56..71, 72..87, 88..99, 24..39)
        assertEquals(expected.map { it.toList() }, parts)
    }

    @Test
    fun rowsAfterTheFirstOnesAreSpreadOverALongList() {
        pass.offerIntros(songs(160), count = 40, batch = 1L, generation = queue.generation)

        assertEquals((0..23).toList(), rows(Tier.CONTEXT))
        assertEquals((40..47) + (80..87), rows(Tier.LIBRARY))
    }

    @Test
    fun nothingIsOfferedAfterTheWaitingSongsWereDropped() {
        val before = queue.generation
        queue.clear()

        pass.offerIntros(songs(30), count = 30, batch = 1L, generation = before)
        assertEquals(0, pass.offerSlice("liked", songs(30), count = 30, budget = 80, batch = 1L, generation = before))

        assertEquals(emptyList<Int>(), rows(Tier.CONTEXT) + rows(Tier.LIBRARY))
    }
}
