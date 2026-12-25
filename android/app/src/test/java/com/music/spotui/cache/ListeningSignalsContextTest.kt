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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks that opening a list records its songs and the visit before the history is trimmed,
 * and that writing the history replaces the previous file in one step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningSignalsContextTest {

    private val now = 1_765_000_000_000L
    private lateinit var dir: File

    @Before
    fun setUp() {
        ListeningSignals.clear()
        dir = Files.createTempDirectory("signals-context").toFile()
    }

    @After
    fun tearDown() {
        ListeningSignals.clear()
        dir.deleteRecursively()
    }

    @Test
    fun openedListKeepsTheMetadataOfItsNewSongsWhenTheHistoryIsTrimmed() {
        // A full history of songs that were only listed once, so every one of them scores zero.
        ListeningSignals.remember((0 until 8_800).map(::song))
        val opened = (20_000 until 20_100).map(::song)

        val visitsBefore = ListeningSignals.rememberContextOpened("playlist:new", opened, now)
        assertEquals(0.0, visitsBefore, 0.0)
        val (known, _) = ListeningSignals.size()
        assertTrue("known songs $known", known <= 8_000)
        for (song in opened) {
            assertNotNull("metadata of ${song.spotifyTrackId}", ListeningSignals.song(song.spotifyTrackId))
        }
        // Opening the list again reports the visit recorded above.
        assertTrue(ListeningSignals.rememberContextOpened("playlist:new", opened, now + 1_000L) >= 0.99)
    }

    @Test
    fun savingReplacesThePreviousFileAndLeavesNoTemporaryFile() {
        ListeningSignals.remember((0 until 50).map(::song))
        val target = File(dir, "cache-signals.bin")
        ListeningSignals.writeForTest(target)
        ListeningSignals.remember((50 until 80).map(::song))
        ListeningSignals.writeForTest(target)
        assertFalse(File(dir, "cache-signals.bin.tmp").exists())
        ListeningSignals.clear()
        ListeningSignals.readForTest(target)
        assertNotNull(ListeningSignals.song(song(79).spotifyTrackId))
    }

    @Test
    fun failedReplaceKeepsWhatWasThereAndRemovesTheTemporaryFile() {
        ListeningSignals.remember((0 until 10).map(::song))
        // The target path is taken by a folder that cannot be replaced.
        val target = File(dir, "cache-signals.bin")
        assertTrue(target.mkdirs())
        File(target, "keep").writeText("previous")
        try {
            ListeningSignals.writeForTest(target)
            fail("the write should report the failed replace")
        } catch (expected: Exception) {
            // Reported to the caller, which schedules another attempt.
        }
        assertEquals("previous", File(target, "keep").readText())
        assertFalse(File(dir, "cache-signals.bin.tmp").exists())
    }

    private fun song(i: Int): SongsModel {
        val id = "t" + i.toString().padStart(21, '0')
        return SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:$id", id)
    }
}
