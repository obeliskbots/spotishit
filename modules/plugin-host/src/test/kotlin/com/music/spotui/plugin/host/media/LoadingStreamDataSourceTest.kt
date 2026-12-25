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
package com.music.spotui.plugin.host.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InterruptedIOException

/** Covers seeking in a song that an extension still loads through a pipe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class LoadingStreamDataSourceTest {

    private val song = ByteArray(300_000) { (it * 31 / 7).toByte() }
    private val atMost = song.size + 1_000L
    private val pipe = KeptPipe(song)
    private val sources = LoadingStreamDataSource.Factory({ pipe.source() }, atMost)
    private val uri = Uri.parse("spotishit-plugin-fd://test/1")

    @Test
    fun aSongThatLoadsIsAsLongAsItCanBeUntilItsEndWasRead() {
        assertEquals(atMost, open(0L).length)
        assertArrayEquals(song, open(0L).readAll())
        assertEquals(song.size - 100L, open(100L).length)
    }

    @Test
    fun aSeekAheadReadsEverythingUpToThere() {
        open(0L).read(1_000)
        val ahead = open(200_000L)
        assertEquals(atMost - 200_000L, ahead.length)
        assertArrayEquals(song.copyOfRange(200_000, 200_500), ahead.read(500))
        // Nothing is left out, so the search of the player can step back and the copy is whole.
        assertArrayEquals(song.copyOfRange(150_000, 150_500), open(150_000L).read(500))
        assertArrayEquals(song, open(0L).readAll())
        assertTrue(pipe.gaps.isEmpty())
    }

    @Test
    fun aSeekPastTheEndIsOutOfRangeAndTheLengthIsKnownAfterwards() {
        val failure = assertThrows(DataSourceException::class.java) { open(song.size + 500L) }
        assertTrue(DataSourceException.isCausedByPositionOutOfRange(failure))
        assertEquals(1_000L, open(song.size - 1_000L).length)
    }

    @Test
    fun aRequestedLengthIsKept() {
        assertEquals(50L, sources.createDataSource().open(DataSpec(uri, 10_000L, 50L)))
    }

    @Test
    fun anotherSeekEndsTheWaitForTheFirst() {
        Thread.currentThread().interrupt()
        assertThrows(InterruptedIOException::class.java) { open(250_000L) }
        assertArrayEquals(song.copyOfRange(120_000, 120_010), open(120_000L).read(10))
    }

    private fun open(position: Long): Opened {
        val source = sources.createDataSource()
        return Opened(source, source.open(DataSpec(uri, position, C.LENGTH_UNSET.toLong())))
    }

    private class Opened(private val source: DataSource, val length: Long) {
        fun read(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var filled = 0
            while (filled < count) {
                val read = source.read(bytes, filled, count - filled)
                if (read < 0) return bytes.copyOf(filled)
                filled += read
            }
            return bytes
        }

        fun readAll(): ByteArray = read(Int.MAX_VALUE / 1_000)
    }

    /** A pipe without a known length whose bytes are kept once they were read, as the playback cache keeps them. */
    private class KeptPipe(private val song: ByteArray) {
        private var reached = 0

        /** Positions that were asked for past the part read so far. */
        val gaps = ArrayList<Long>()

        fun source(): DataSource = object : BaseDataSource(false) {
            private var position = 0

            override fun open(dataSpec: DataSpec): Long {
                if (dataSpec.position > reached) gaps += dataSpec.position
                position = dataSpec.position.toInt()
                return dataSpec.length
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= song.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, song.size - position, 7_000)
                song.copyInto(buffer, offset, position, position + count)
                position += count
                reached = maxOf(reached, position)
                return count
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
    }
}
