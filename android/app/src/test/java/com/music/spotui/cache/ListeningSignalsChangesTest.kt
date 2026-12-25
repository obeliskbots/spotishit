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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks that a play is stored without the whole history, and that the history read back is the same. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningSignalsChangesTest {
    private val now = 1_765_000_000_000L
    private lateinit var dir: File
    private lateinit var target: File
    private val list get() = File(target.path + ".changes")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("signals-changes").toFile()
        target = File(dir, "cache-signals.bin")
        ListeningSignals.clear()
        ListeningSignals.rememberContextOpened("playlist:one", (0 until 60).map(::song), now)
        ListeningSignals.writeForTest(target)
    }

    @After
    fun tearDown() {
        ListeningSignals.clear()
        dir.deleteRecursively()
    }

    private fun song(number: Int) = SongsModel(
        id = number,
        title = "Söng $number",
        album = "Album",
        singer = "Artist",
        coverUri = "https://example.org/$number.jpg",
        url = "https://example.org/$number",
        spotifyTrackId = number.toString().padStart(22, '0'),
        durationMs = 200_000,
    )

    private fun id(number: Int) = song(number).spotifyTrackId

    /** An hour of listening: finished, skipped and new songs. */
    private fun listen() {
        for (number in listOf(3, 4, 5, 70, 3)) {
            val at = now + number * 60_000L
            ListeningSignals.remember(listOf(song(number)))
            ListeningSignals.notePlayStarted(id(number), at)
            ListeningSignals.notePlayEnded(id(number), if (number == 4) 10_000L else 199_000L, 200_000L, at + 30_000L)
        }
    }

    @Test
    fun playsAreAddedBesideTheHistoryAndReadBackTheSame() {
        val stored = target.readBytes()
        listen()
        assertTrue(ListeningSignals.storeChangesForTest(target))
        assertTrue("the history is not written again", stored.contentEquals(target.readBytes()))

        val later = now + 86_400_000L
        val scores = ListeningSignals.scoresForTest(later)
        val predictions = ListeningSignals.predictions(20, later)
        ListeningSignals.readForTest(target)
        assertEquals(scores, ListeningSignals.scoresForTest(later))
        assertEquals("also where the last song was", predictions, ListeningSignals.predictions(20, later))
        assertEquals(song(70), ListeningSignals.song(id(70)))
    }

    @Test
    fun aHistoryThatWasWrittenHoldsThePlaysOnce() {
        listen()
        ListeningSignals.storeChangesForTest(target)
        val old = list.readBytes()
        ListeningSignals.writeForTest(target)
        assertFalse(list.exists())
        val scores = ListeningSignals.scoresForTest(now)
        assertTrue("nothing is left to add", ListeningSignals.storeChangesForTest(target))
        assertFalse(list.exists())
        // The app ended after the history was written and before the list was removed.
        list.writeBytes(old)
        ListeningSignals.readForTest(target)
        assertEquals(scores, ListeningSignals.scoresForTest(now))
    }

    @Test
    fun playsThatCouldNotBeAddedStayForTheWholeHistory() {
        list.mkdirs()
        listen()
        assertFalse(ListeningSignals.storeChangesForTest(target))
        list.delete()
        val scores = ListeningSignals.scoresForTest(now)
        ListeningSignals.writeForTest(target)
        ListeningSignals.readForTest(target)
        assertEquals(scores, ListeningSignals.scoresForTest(now))
        assertNotNull(ListeningSignals.song(id(70)))
    }

    @Test
    fun aClearedHistoryDoesNotComeBack() {
        listen()
        ListeningSignals.storeChangesForTest(target)
        ListeningSignals.clear()
        ListeningSignals.writeForTest(target)
        ListeningSignals.readForTest(target)
        assertEquals(0 to 0, ListeningSignals.size())
    }

    @Test
    fun aSongThatStartsBeforeTheHistoryWasReadIsTheLastOne() {
        listen()
        ListeningSignals.storeChangesForTest(target)
        ListeningSignals.clear()
        val later = now + 86_400_000L
        ListeningSignals.rememberContextOpened("playlist:one", (0 until 60).map(::song), later)
        ListeningSignals.notePlayStarted(id(20), later)
        assertTrue(ListeningSignals.readStoredForTest(target))
        assertEquals(id(21), ListeningSignals.predictions(1, later).single().trackId)
    }
}
