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
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that the listening history survives a read error at start-up (it is read again and
 * merged before the file is replaced), that a damaged file is set aside, that a write which
 * stops part-way leaves no temporary file, and that a list visit scheduled before the history
 * was cleared is not recorded afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningSignalsRecoveryTest {

    private lateinit var dir: File
    private lateinit var target: File

    @Before
    fun setUp() {
        ListeningSignals.clear()
        dir = Files.createTempDirectory("signals-recovery").toFile()
        target = File(dir, "cache-signals.bin")
    }

    @After
    fun tearDown() {
        ListeningSignals.openForRead = { file -> Files.newInputStream(file.toPath()) }
        ListeningSignals.afterTracksWritten = null
        ListeningSignals.clear()
        dir.deleteRecursively()
    }

    @Test
    fun readErrorAtStartIsReadAgainAndMergedBeforeTheFileIsReplaced() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        ListeningSignals.clear()

        var failures = 1
        ListeningSignals.openForRead = { file ->
            if (failures-- > 0) throw IOException("storage busy") else FileInputStream(file)
        }
        assertFalse(ListeningSignals.readStoredForTest(target))
        assertTrue(ListeningSignals.loadPendingForTest())
        // Songs recorded since start-up.
        ListeningSignals.remember((100 until 105).map(::song))

        ListeningSignals.writeForTest(target)
        assertFalse(ListeningSignals.loadPendingForTest())
        ListeningSignals.readForTest(target)
        assertNotNull("stored song kept", ListeningSignals.song(song(3).spotifyTrackId))
        assertNotNull("new song kept", ListeningSignals.song(song(102).spotifyTrackId))
    }

    @Test
    fun historyThatStaysUnreadableIsNotReplaced() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        val stored = target.readBytes()
        ListeningSignals.clear()

        ListeningSignals.openForRead = { throw IOException("storage busy") }
        assertFalse(ListeningSignals.readStoredForTest(target))
        ListeningSignals.remember((100 until 105).map(::song))
        try {
            ListeningSignals.writeForTest(target)
            fail("the write must wait until the stored history can be read")
        } catch (expected: IOException) {
            // Reported to the caller, which tries again later.
        }
        assertArrayEquals(stored, target.readBytes())
        assertFalse(File(dir, "cache-signals.bin.tmp").exists())

        // Clearing the history on purpose allows the file to be replaced.
        ListeningSignals.clear()
        ListeningSignals.writeForTest(target)
        assertFalse(ListeningSignals.loadPendingForTest())
    }

    @Test
    fun historyClearedWhileTheStoredFileIsReadIsNotAddedBack() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        ListeningSignals.clear()

        // "Clear playback cache" with the history option runs while the stored file is read.
        ListeningSignals.openForRead = { file ->
            ListeningSignals.clear()
            Files.newInputStream(file.toPath())
        }
        assertTrue(ListeningSignals.readStoredForTest(target))
        assertNull(ListeningSignals.song(song(3).spotifyTrackId))
        assertEquals(0, ListeningSignals.size().first)

        // The next write stores the cleared history.
        ListeningSignals.openForRead = { file -> Files.newInputStream(file.toPath()) }
        ListeningSignals.writeForTest(target)
        ListeningSignals.readForTest(target)
        assertEquals(0, ListeningSignals.size().first)
    }

    @Test
    fun accessErrorKeepsTheStoredHistoryPending() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        val stored = target.readBytes()
        ListeningSignals.clear()

        ListeningSignals.openForRead = { throw SecurityException("access denied") }
        assertFalse(ListeningSignals.readStoredForTest(target))
        assertTrue(ListeningSignals.loadPendingForTest())
        try {
            ListeningSignals.writeForTest(target)
            fail("the write must wait until the stored history can be read")
        } catch (expected: IOException) {
            // Reported to the caller, which tries again later.
        }
        assertArrayEquals(stored, target.readBytes())
    }

    @Test
    fun storedHistoryAddedAfterStartIsTrimmedToItsLimit() {
        val stored = (0 until 8_000).associate { i -> "stored$i" to ListeningSignals.Track(plays = 1, lastPlayed = 1_000L + i) }
        ListeningSignals.putForTest(stored, emptyMap())
        ListeningSignals.writeForTest(target)
        ListeningSignals.clear()

        // Songs recorded since start-up, then the stored history is read and added.
        ListeningSignals.remember((0 until 1_500).map(::song))
        assertTrue(ListeningSignals.readStoredForTest(target))
        val (known, _) = ListeningSignals.size()
        assertTrue("known songs $known", known <= 8_800)
    }

    @Test
    fun damagedHistoryIsSetAsideAndStartsEmpty() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        target.writeBytes(target.readBytes().also { it[it.size / 2]++ })
        ListeningSignals.clear()
        assertTrue(ListeningSignals.readStoredForTest(target))
        assertFalse(ListeningSignals.loadPendingForTest())
        assertFalse(target.exists())
        assertTrue(File(dir, "cache-signals.bin.corrupt").isFile())
        assertEquals(0, ListeningSignals.size().first)
    }

    @Test
    fun historyStoredAsJsonByAnEarlierVersionIsReadAndReplaced() {
        val json = File(dir, "cache-signals.json")
        val id = song(7).spotifyTrackId
        json.writeText(
            """{"v":1,"tracks":[{"i":"$id","ps":2.5,"pa":1000,"ss":0.5,"sa":2000,"n":4,"c":3,"k":1,"lp":1000,"ls":2000,"x":["playlist:a"],""" +
                """"m":{"id":7,"t":"Song 7","al":"Album","a":"Artist","c":"","u":"spotify:track:$id","e":true,"d":180000}}],""" +
                """"contexts":[{"i":"playlist:a","vs":2,"va":1000,"ps":1,"pa":1000,"lv":1000,"lp":1000,"t":["$id"]}],""" +
                """"recent":["playlist:a"],"lastCtx":"playlist:a","lastTrack":"$id"}""",
        )
        assertTrue(ListeningSignals.readStoredForTest(target))
        assertEquals(song(7).copy(explicit = true, durationMs = 180_000), ListeningSignals.song(id))
        val affinity = ListeningSignals.affinity(id, 3_000L)
        assertTrue(affinity > 2.5)

        ListeningSignals.writeForTest(target)
        assertFalse("the JSON file is replaced", json.exists())
        ListeningSignals.clear()
        ListeningSignals.readForTest(target)
        assertEquals(affinity, ListeningSignals.affinity(id, 3_000L), 0.0)
        assertEquals(listOf("playlist:a"), ListeningSignals.frequentPlaylists(3_000L).map { "playlist:$it" })
    }

    @Test
    fun damagedJsonOfAnEarlierVersionIsSetAsideAndStartsEmpty() {
        val json = File(dir, "cache-signals.json")
        json.writeText("{\"v\":1,\"tracks\":[{\"i\":\"t1\",")
        assertTrue(ListeningSignals.readStoredForTest(target))
        assertFalse(json.exists())
        assertTrue(File(dir, "cache-signals.json.corrupt").isFile())
        assertEquals(0, ListeningSignals.size().first)
    }

    @Test
    fun writeThatStopsBeforeTheMoveLeavesNoTemporaryFile() {
        ListeningSignals.remember((0 until 10).map(::song))
        ListeningSignals.writeForTest(target)
        val stored = target.readBytes()
        ListeningSignals.remember((10 until 20).map(::song))
        ListeningSignals.afterTracksWritten = { throw IOException("storage full") }
        try {
            ListeningSignals.writeForTest(target)
            fail("the stopped write is reported")
        } catch (expected: IOException) {
            // Reported to the caller, which tries again later.
        }
        assertFalse(File(dir, "cache-signals.bin.tmp").exists())
        assertArrayEquals(stored, target.readBytes())
    }

    @Test
    fun listVisitScheduledBeforeTheHistoryWasClearedIsNotRecorded() {
        val app = RuntimeEnvironment.getApplication()
        // Only the history is exercised here; nothing is cached ahead.
        CacheSettings.setSmartPrefetch(app, false)
        val contextId = "playlist:clear-test-${System.nanoTime()}"
        val shown = (0 until 5).map(::song)
        PredictiveCache.onContextOpened(app, contextId, shown)
        assertTrue(ListeningSignals.contextVisits(contextId) > 0.0)
        // A longer version of the list arrives at once, so a combined pass is scheduled.
        PredictiveCache.onContextOpened(app, contextId, shown + song(5))

        ListeningSignals.clear()
        PredictiveCache.cancelAll()
        Thread.sleep(1_500L)
        assertEquals(0.0, ListeningSignals.contextVisits(contextId), 0.0)
        CacheSettings.setSmartPrefetch(app, true)
    }

    private fun song(i: Int): SongsModel {
        val id = "t" + i.toString().padStart(21, '0')
        return SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:$id", id)
    }
}
