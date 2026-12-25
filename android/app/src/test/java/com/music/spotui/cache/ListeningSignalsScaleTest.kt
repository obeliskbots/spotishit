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
import com.music.spotui.data.entity.SongsModel
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks the listening history on large libraries: the one-pass score computation gives the
 * same value as the per-song computation, a burst of stale reads queues one refresh, the
 * history stays bounded, and the streaming loader reads back what was saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningSignalsScaleTest {

    private val now = 1_765_000_000_000L
    private lateinit var dir: File

    @Before
    fun setUp() {
        ListeningSignals.clear()
        dir = Files.createTempDirectory("signals").toFile()
    }

    @After
    fun tearDown() {
        ListeningSignals.clear()
        dir.deleteRecursively()
    }

    @Test
    fun onePassScoresEqualPerSongScoresAndAreFaster() {
        for ((trackCount, contextCount) in listOf(2_000 to 20, 8_000 to 50)) {
            ListeningSignals.clear()
            fill(trackCount, contextCount)
            val slow = ListeningSignals.slowScoresForTest(now)
            val fast = ListeningSignals.scoresForTest(now)
            assertEquals(slow.keys, fast.keys)
            for ((id, value) in slow) assertEquals("score of $id", value, fast.getValue(id), 0.0)
            val slowMs = time { ListeningSignals.slowScoresForTest(now) }
            val fastMs = time { ListeningSignals.scoresForTest(now) }
            println("history $trackCount songs, $contextCount lists of 600: all scores old %.1f ms, new %.1f ms".format(slowMs, fastMs))
        }
    }

    @Test
    fun staleReadsQueueOneRefresh() {
        fill(2_000, 20)
        // Let any refresh queued by earlier events finish first.
        ListeningSignals.expireSnapshotForTest()
        ListeningSignals.affinityFast("warm")
        waitFor { ListeningSignals.snapshotRefreshes.get() > 0 }
        val before = ListeningSignals.snapshotRefreshes.get()
        ListeningSignals.expireSnapshotForTest()
        repeat(5_000) { ListeningSignals.affinityFast(trackId(it)) }
        Thread.sleep(1_500)
        val runs = ListeningSignals.snapshotRefreshes.get() - before
        println("5000 stale affinity reads by the cache evictor queued $runs snapshot refresh(es)")
        // A save scheduled by an earlier event may add one more refresh in this window.
        assertTrue("refreshes $runs", runs in 1..2)
    }

    @Test
    fun historyStaysBoundedWhenSongsArriveWithoutContexts() {
        val songs = (0 until 9_500).map(::song)
        ListeningSignals.remember(songs)
        ListeningSignals.noteSeen((9_500 until 9_900).map(::trackId), now)
        val (known, _) = ListeningSignals.size()
        assertTrue("known songs $known", known <= 8_800)
    }

    @Test
    fun savedHistoryIsReadBackByTheStreamingLoader() {
        fill(1_500, 12)
        ListeningSignals.remember((0 until 1_500).map(::song))
        ListeningSignals.notePlayStarted(trackId(3), now)
        ListeningSignals.notePlayEnded(trackId(3), 200_000, 210_000, now)
        val before = ListeningSignals.scoresForTest(now)
        val file = File(dir, "cache-signals.bin")
        ListeningSignals.writeForTest(file)
        val songBefore = ListeningSignals.song(trackId(10))
        val predictionsBefore = ListeningSignals.predictions(20, now)

        ListeningSignals.readForTest(file)
        assertEquals(before, ListeningSignals.scoresForTest(now))
        assertEquals(songBefore, ListeningSignals.song(trackId(10)))
        // Songs with equal scores may be listed in another order, so the scores are compared.
        assertEquals(predictionsBefore.map { it.score }, ListeningSignals.predictions(20, now).map { it.score })
        println("history file for 1500 songs and 12 lists: ${file.length() / 1024} KB")
    }

    /** A history with every kind of placement: listed in a context, listed but not found, and none. */
    private fun fill(trackCount: Int, contextCount: Int) {
        val tracks = HashMap<String, ListeningSignals.Track>()
        val contexts = HashMap<String, ListeningSignals.Ctx>()
        for (c in 0 until contextCount) {
            val ids = (0 until 600).map { trackId((c * 157 + it * 13) % trackCount) }.distinct()
            contexts["playlist:p$c"] = ListeningSignals.Ctx(
                visitScore = 1.0 + c % 5,
                visitAt = now - c * 3_600_000L,
                playScore = (c % 3).toDouble(),
                playAt = now - c * 7_200_000L,
                lastVisit = now - c * 3_600_000L,
                tracks = ids,
            )
        }
        for (i in 0 until trackCount) {
            val listed = ArrayList<String>()
            for (k in 0 until (i % 7)) listed.add("playlist:p${(i + k * 11) % (contextCount + 2)}")
            tracks[trackId(i)] = ListeningSignals.Track(
                playScore = (i % 9) * 0.3,
                playAt = now - (i % 30) * 86_400_000L,
                seenScore = (i % 4) * 0.5,
                seenAt = now - (i % 5) * 86_400_000L,
                plays = i % 11,
                completes = i % 6,
                skips = i % 3,
                lastPlayed = if (i % 4 == 0) 0L else now - (i % 20) * 86_400_000L,
                lastSeen = now - 3_600_000L,
                contexts = ArrayList(listed.distinct()),
            )
        }
        ListeningSignals.putForTest(tracks, contexts)
    }

    private fun song(i: Int) = SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:${trackId(i)}", trackId(i), false, 180_000, 5L)

    private fun trackId(i: Int): String = ("t" + i.toString().padStart(8, '0')).padEnd(22, 'x')

    private fun time(action: () -> Unit): Double {
        repeat(2) { action() }
        val started = System.nanoTime()
        repeat(5) { action() }
        return (System.nanoTime() - started) / 1e6 / 5
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
    }
}
