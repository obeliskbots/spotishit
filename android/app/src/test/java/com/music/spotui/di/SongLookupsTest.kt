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

package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the bounded song lookups that replaced the player's unbounded registries. */
class SongLookupsTest {

    private fun song(i: Int, cover: String = "c$i") =
        SongsModel(i, "Title $i", "Album", "Artist", cover, "query:$i", "spotify$i".padEnd(22, '0'), i % 2 == 0, 1_000 + i)

    @Test
    fun queueAndPreviousQueueAreAlwaysFound() {
        val lookups = SongLookups()
        val first = (0 until 2_000).map { song(it) }
        val second = (5_000 until 5_100).map { song(it) }
        lookups.setQueue(first)
        assertSame(first[1_999], lookups.byUrl("query:1999"))
        lookups.setQueue(second)
        assertSame("the previous queue stays findable", first[10], lookups.byUrl("query:10"))
        assertSame(second[3], lookups.bySpotifyId(second[3].spotifyTrackId))
        lookups.setQueue((9_000 until 9_010).map { song(it) })
        assertNull("the queue before the previous one is dropped", lookups.byUrl("query:10"))
    }

    @Test
    fun onlyTheLastScreenListsAreKept() {
        val lookups = SongLookups(listLimit = 3)
        val lists = (0 until 5).map { n -> (0 until 500).map { song(n * 1_000 + it) } }
        lists.forEach(lookups::addList)
        assertNull(lookups.byUrl("query:0"))
        assertNull(lookups.byUrl("query:1000"))
        assertSame(lists[4][7], lookups.byUrl("query:4007"))
        // Adding the same list object again only moves it to the front.
        lookups.addList(lists[2])
        lookups.addList((7_000 until 7_100).map { song(it) })
        assertSame(lists[2][1], lookups.byUrl("query:2001"))
        assertSame(lists[4][1], lookups.byUrl("query:4001"))
        assertNull(lookups.byUrl("query:3001"))
    }

    @Test
    fun aListTakesOverTheEqualSongsOfAShuffledQueue() {
        val lookups = SongLookups()
        val queue = (100 until 200).map { song(it) }.shuffled()
        lookups.setQueue(queue)
        val read = (100 until 200).map { if (it == 107) song(it, cover = "new") else song(it) } + song(500)
        val shared = lookups.asQueued(read)
        assertEquals(read, shared)
        val queued = queue.associateBy { it.id }
        shared.filter { it.id != 107 && it.id != 500 }.forEach { assertSame(queued[it.id], it) }
    }

    @Test
    fun aListIsLetGoOnceNoPageHoldsIt() {
        val lookups = SongLookups()
        val open = (0 until 100).map { song(it) }
        lookups.addList(open)
        addListOfAClosedPage(lookups)
        val deadline = System.currentTimeMillis() + 5_000L
        while (lookups.byUrl("query:1000") != null && System.currentTimeMillis() < deadline) {
            System.gc()
            lookups.releaseClosedLists()
        }
        assertNull(lookups.byUrl("query:1000"))
        assertSame(open[5], lookups.byUrl("query:5"))
    }

    @Test
    fun thePreviousQueueIsLetGoOnceItsSongNoLongerPlays() {
        val lookups = SongLookups()
        val first = (0 until 10).map { song(it) }
        val second = (20 until 30).map { song(it) }
        lookups.setQueue(first)
        lookups.setQueue(second)
        lookups.releaseClosedLists(playing = "query:3")
        assertSame("its song still plays", first[3], lookups.byUrl("query:3"))
        lookups.releaseClosedLists(playing = "query:21")
        assertNull(lookups.byUrl("query:3"))
        assertSame(second[1], lookups.byUrl("query:21"))
    }

    /** A function of its own, so that no variable of the test still refers to the list. */
    private fun addListOfAClosedPage(lookups: SongLookups) = lookups.addList((1_000 until 1_100).map { song(it) })

    @Test
    fun theLastOfSeveralEqualSongsIsFoundAndBlankIdsAreNot() {
        val songs = listOf(song(1), song(2), song(1, "later"), song(3).copy(url = "own file", spotifyTrackId = " "))
        val lookups = SongLookups().apply { addList(songs) }
        assertSame(songs[2], lookups.byUrl("query:1"))
        assertSame(songs[2], lookups.bySpotifyId(songs[0].spotifyTrackId))
        assertSame(songs[3], lookups.byUrl("own file"))
        assertNull(lookups.bySpotifyId(" "))
        assertNull(SongLookups().apply { addList(emptyList()) }.byUrl("query:1"))
    }

    @Test
    fun ownEntriesAreBoundedAndQueueReplacesStaleOnes() {
        val lookups = SongLookups()
        val covers = SongRegistry(lookups, limit = 100) { l, key -> l.byUrl(key)?.coverUri }
        repeat(1_000) { covers["query:$it"] = "own$it" }
        assertEquals(100, covers.ownSize)
        assertEquals("own999", covers["query:999"])
        assertNull(covers["query:0"])
        // A queue holding song 999 with a newer cover answers instead of the older own entry.
        lookups.setQueue(listOf(song(999, cover = "fresh")))
        assertEquals("fresh", covers["query:999"])
        // A later own write (for example a cover fix) wins again until the next queue.
        covers["query:999"] = "patched"
        assertEquals("patched", covers["query:999"])
    }

    @Test
    fun registeringALargeQueueIsCheap() {
        val lookups = SongLookups()
        val registries = List(8) { SongRegistry(lookups) { l, key -> l.byUrl(key) } }
        val queue = (0 until 10_000).map { song(it) }
        val started = System.nanoTime()
        repeat(20) { lookups.setQueue(queue.toList()) }
        val ms = (System.nanoTime() - started) / 1e6 / 20
        println("indexing a 10000-song queue for 8 lookup tables: %.1f ms".format(ms))
        assertTrue(registries.all { it.ownSize == 0 })
        assertSame(queue[9_999], registries[0]["query:9999"])
    }
}
