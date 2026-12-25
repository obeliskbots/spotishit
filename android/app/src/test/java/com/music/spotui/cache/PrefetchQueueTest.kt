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
import android.content.Context
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks the order in which waiting songs are prepared, and when an offer counts as a new one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrefetchQueueTest {

    private val prepared = Collections.synchronizedList(ArrayList<String>())
    private val finished = Semaphore(0)
    private val gate = CountDownLatch(1)
    @Volatile private var context: Context? = RuntimeEnvironment.getApplication()

    /** Its only worker holds the first song until [gate] opens, so the others wait together. */
    private val queue = PrefetchQueue(
        context = { context },
        prepare = { _, job ->
            gate.await(30, TimeUnit.SECONDS)
            prepared += "${job.tier} ${job.song.id}"
            finished.release()
        },
        prepareInstant = { _, _ -> },
    ).apply { useOneWorker() }

    @After
    fun tearDown() {
        gate.countDown()
        queue.clear()
    }

    private fun song(id: Int, trackId: String = "song$id".padEnd(22, 'x')) =
        SongsModel(id, "Song $id", "Album", "Artist", "", "spotify:track:$trackId", trackId)

    private fun offer(id: Int, tier: Tier, batch: Long = 1L, index: Int = 0, visibleGen: Long = 0L): Boolean =
        queue.offer(song(id), tier, wholeSong = false, batch = batch, index = index, visibleGen = visibleGen)

    private fun await(songs: Int) = assertTrue("prepared $prepared", finished.tryAcquire(songs, 30, TimeUnit.SECONDS))

    @Test
    fun urgentSongsComeFirstThenNewerOffersThenTheOrderOfTheList() {
        offer(1, Tier.DEEP)
        offer(2, Tier.LIBRARY)
        offer(3, Tier.CONTEXT, batch = 1L, index = 0)
        offer(5, Tier.CONTEXT, batch = 2L, index = 1)
        offer(4, Tier.CONTEXT, batch = 2L, index = 0)
        offer(6, Tier.VISIBLE)
        offer(7, Tier.QUEUE)
        gate.countDown()
        await(7)
        assertEquals(listOf("DEEP 1", "VISIBLE 6", "QUEUE 7", "CONTEXT 4", "CONTEXT 5", "CONTEXT 3", "LIBRARY 2"), prepared)
    }

    @Test
    fun aSongWaitsOnceInEachPriorityUntilTheScreenReportsItAgain() {
        assertTrue(offer(1, Tier.QUEUE))
        assertFalse("waits already", offer(1, Tier.QUEUE, batch = 2L))
        assertTrue("another priority", offer(1, Tier.CONTEXT))

        assertTrue(offer(2, Tier.VISIBLE, visibleGen = queue.nextVisibleGeneration()))
        val first = PrefetchJob(song(2), Tier.VISIBLE, false, 1L, 0, visibleGen = 1L)
        assertFalse(queue.isStale(first))
        assertTrue("a newer report of the screen", offer(2, Tier.VISIBLE, visibleGen = queue.nextVisibleGeneration()))
        assertTrue(queue.isStale(first))
        assertFalse("the renewed offer took its place", queue.holds(first))
    }

    @Test
    fun songsThatCannotBeCachedAreNotTaken() {
        assertFalse(queue.offer(song(1, trackId = "short"), Tier.NEXT, wholeSong = true, batch = 1L, index = 0))
        assertFalse(queue.offer(song(1).copy(url = ""), Tier.NEXT, wholeSong = true, batch = 1L, index = 0))
        assertEquals(0, queue.size)
    }

    @Test
    fun clearedSongsAreNotPrepared() {
        offer(1, Tier.QUEUE)
        offer(2, Tier.QUEUE, index = 1)
        assertTrue(queue.hasNearSongs())
        val before = queue.generation
        queue.clear()
        assertNotEquals(before, queue.generation)
        assertEquals(0, queue.size)
        assertTrue("it can be offered again", offer(2, Tier.QUEUE))
        gate.countDown()
        await(1)
    }

    @Test
    fun aSongOfferedBeforeTheCacheHasStartedCanBeOfferedAgain() {
        gate.countDown()
        val app = context
        context = null
        offer(1, Tier.NEXT)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (queue.size > 0 && System.nanoTime() < end) Thread.sleep(5)
        context = app
        assertTrue("the song still counts as waiting", offer(1, Tier.NEXT))
        await(1)
        assertEquals(listOf("NEXT 1"), prepared)
    }
}
