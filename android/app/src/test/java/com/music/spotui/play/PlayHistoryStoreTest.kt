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

package com.music.spotui.play

import android.app.Application
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies how [PlayHistory] stores plays: a play is appended to the history file, smart-shuffle
 * reads see the newest entries in order, a damaged line does not hide the lines after it, and the
 * file is cut back to the newest 3,000 entries once it holds more than 3,500 lines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayHistoryStoreTest {

    private lateinit var history: File

    @Before
    fun setUp() {
        PlayHistory.resetForTest()
        history = File(RuntimeEnvironment.getApplication().filesDir, "nbplay/history.tsv")
        history.parentFile?.mkdirs()
        history.delete()
    }

    @After
    fun tearDown() {
        history.delete()
        PlayHistory.resetForTest()
    }

    private fun entry(n: Int) = PlayHistory.Entry().apply {
        ts = 1_000L + n
        sid = "sid$n"
        id = n
        durMs = 200_000L
        playedMs = 190_000L
        title = "Title $n"
        artist = "Artist $n"
        album = "Album $n"
    }

    private fun line(n: Int) = "${1_000L + n}\tsid$n\t$n\t200000\t190000\tTitle $n\tArtist $n\tAlbum $n"

    @Test
    fun recordedPlaysAreAppendedAndReadInOrder() {
        PlayHistory.record(entry(1))
        PlayHistory.record(entry(2))

        assertEquals(listOf(line(1), line(2)), history.readLines())
        assertEquals(listOf("sid1", "sid2"), PlayHistory.recent(10).map { it.sid })
        assertEquals(listOf("sid2"), PlayHistory.recent(1).map { it.sid })
    }

    @Test
    fun aDamagedLineDoesNotHideLaterEntries() {
        history.writeText(line(1) + "\n" + "12x\tsid\tnot-a-number\t0\t0\tT\tA\tB\n" + line(3) + "\n")

        assertEquals(listOf("sid1", "sid3"), PlayHistory.recent(10).map { it.sid })
    }

    @Test
    fun theFileIsCutBackToTheNewestEntriesPastTheLimit() {
        history.writeText((1..3_500).joinToString("") { line(it) + "\n" })

        PlayHistory.record(entry(3_501))

        val lines = history.readLines()
        assertEquals(3_000, lines.size)
        assertEquals(line(502), lines.first())
        assertEquals(line(3_501), lines.last())
        assertEquals("sid3501", PlayHistory.recent(1).single().sid)
    }

    @Test
    fun cuttingTheFileBackLeavesTheEarlierFileUntilTheNewOneIsComplete() {
        history.writeText((1..3_500).joinToString("") { line(it) + "\n" })
        // A second name for the file shows whether it is emptied and written over in place, which
        // would lose the history when the process ends or the storage runs full meanwhile.
        val sameFile = File(history.parentFile, "history-link.tsv").apply { delete() }
        Files.createLink(sameFile.toPath(), history.toPath())

        PlayHistory.record(entry(3_501))

        assertEquals(3_000, history.readLines().size)
        assertEquals(3_501, sameFile.readLines().size)
        sameFile.delete()
    }

    @Test
    fun aPlayBelowTheLimitDoesNotRewriteTheFile() {
        history.writeText((1..3_499).joinToString("") { line(it) + "\n" })

        PlayHistory.record(entry(3_500))

        assertEquals(3_500, history.readLines().size)
        assertEquals(3_000, PlayHistory.recent(5_000).size)
    }
}
