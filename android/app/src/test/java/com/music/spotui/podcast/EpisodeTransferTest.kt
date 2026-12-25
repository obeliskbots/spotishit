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

package com.music.spotui.podcast

import com.music.spotui.podcast.EpisodeTransfer.End
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [EpisodeTransfer]: a file is continued only when it is the same one, and never fills the phone. */
class EpisodeTransferTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val audio = AudioHost.audio(400_000)
    private val host = AudioHost(audio)
    private val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val part: File by lazy { File(folder.root, "episode.part") }

    private fun transfer(free: Long = Long.MAX_VALUE) = EpisodeTransfer(client, part, "test") { free }

    @After
    fun close() = host.close()

    @Test
    fun aFileArrivesWhole() {
        val steps = ArrayList<Pair<Long, Long>>()
        assertEquals(End.DONE, transfer().attempt(host.address) { saved, total -> steps += saved to total })
        assertArrayEquals(audio, part.readBytes())
        assertEquals(0L to 400_000L, steps.first())
        assertEquals(400_000L to 400_000L, steps.last())
        assertEquals(steps.map { it.first }.sorted(), steps.map { it.first })
    }

    @Test
    fun aBrokenTransferGoesOnWhereItStopped() {
        host.cutAfter = 250_000
        assertEquals(End.BROKEN, transfer().attempt(host.address) { _, _ -> })
        val kept = part.length()
        assertTrue("$kept bytes kept", kept in 1L..250_000L)
        val steps = ArrayList<Long>()
        assertEquals(End.DONE, transfer().attempt(host.address) { saved, _ -> steps += saved })
        assertEquals("the progress goes on, too", kept, steps.first())
        assertEquals("bytes=${(kept - EpisodeTransfer.COMPARED).coerceAtLeast(0)}-", host.requests.last().second)
        assertArrayEquals(audio, part.readBytes())
    }

    @Test
    fun anotherVersionOfTheFileIsNotJoinedToTheFirst() {
        host.cutAfter = 250_000
        transfer().attempt(host.address) { _, _ -> }
        // The host put other advertisements into the file.
        host.file = AudioHost.audio(420_000, seed = 2)
        assertEquals(End.RESTART, transfer().attempt(host.address) { _, _ -> })
        assertFalse(part.exists())
        assertEquals(End.DONE, transfer().attempt(host.address) { _, _ -> })
        assertArrayEquals(host.file, part.readBytes())
    }

    @Test
    fun aShorterVersionBeginsAnew() {
        host.cutAfter = 300_000
        transfer().attempt(host.address) { _, _ -> }
        host.file = AudioHost.audio(100_000, seed = 3)
        assertEquals(End.RESTART, transfer().attempt(host.address) { _, _ -> })
        assertFalse(part.exists())
    }

    @Test
    fun aCompleteFileThatWasNotPutInPlaceIsConfirmedWithItsEnd() {
        transfer().attempt(host.address) { _, _ -> }
        assertEquals(End.DONE, transfer().attempt(host.address) { _, _ -> })
        assertArrayEquals(audio, part.readBytes())
    }

    @Test
    fun aFullPhoneIsNoticedBeforeAnythingIsWritten() {
        assertEquals(End.FULL, transfer(free = 1_000_000L).attempt(host.address) { _, _ -> })
        assertFalse(part.exists())
        assertEquals(End.DONE, transfer(free = EpisodeTransfer.RESERVE + audio.size).attempt(host.address) { _, _ -> })
    }

    @Test
    fun errorsAndPagesAreNoAudio() {
        host.error = 404
        assertEquals(End.GONE, transfer().attempt(host.address) { _, _ -> })
        host.error = 503
        assertEquals(End.BROKEN, transfer().attempt(host.address) { _, _ -> })
        host.error = 0
        host.contentType = "text/html; charset=utf-8"
        assertEquals(End.GONE, transfer().attempt(host.address) { _, _ -> })
        assertEquals(End.GONE, transfer().attempt("no address") { _, _ -> })
        assertFalse(part.exists())
    }

    @Test
    fun theAddressBehindARedirectIsRemembered() {
        host.redirect = "/version-a.mp3"
        val transfer = transfer()
        assertEquals(End.DONE, transfer.attempt(host.address) { _, _ -> })
        assertTrue(transfer.servedFrom, transfer.servedFrom.endsWith("/version-a.mp3"))
        assertEquals("audio/mpeg", transfer.contentType)
    }

    @Test
    fun aCancelledTransferEndsAtOnce() {
        host.slow = 20L
        val transfer = transfer()
        val started = System.nanoTime()
        assertEquals(End.BROKEN, transfer.attempt(host.address) { saved, _ -> if (saved > 0L) transfer.cancel() })
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 900L)
        assertEquals("and does not begin again", End.BROKEN, transfer.attempt(host.address) { _, _ -> })
    }
}
