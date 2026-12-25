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

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ranged reads of a stream whose address names its length. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RangedReadDataSourceTest {

    /** Serves [bytes] for each opened range and records the ranges asked for. */
    private class FakeUpstream(private val bytes: ByteArray) : DataSource {
        val opened = mutableListOf<Pair<Long, Long>>()
        private var position = 0
        private var end = 0
        private var uri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opened += dataSpec.position to dataSpec.length
            uri = dataSpec.uri
            position = dataSpec.position.toInt()
            end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size else (position + dataSpec.length).toInt()
            return (end - position).toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= end) return C.RESULT_END_OF_INPUT
            val count = minOf(length, end - position)
            System.arraycopy(bytes, position, buffer, offset, count)
            position += count
            return count
        }

        override fun getUri(): Uri? = uri

        override fun close() = Unit
    }

    private fun readAll(source: DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(3)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    @Test
    fun aStreamIsReadAsBoundedRangesUpToItsLength() {
        val bytes = ByteArray(10) { it.toByte() }
        val upstream = FakeUpstream(bytes)
        val source = RangedReadDataSource(upstream, rangeBytes = 4)
        val length = source.open(DataSpec(Uri.parse("https://r1.example.invalid/videoplayback?clen=10&c=VISIONOS")))
        assertEquals(10L, length)
        assertArrayEquals(bytes, readAll(source))
        assertEquals(listOf(0L to 4L, 4L to 4L, 8L to 2L), upstream.opened)
    }

    @Test
    fun aReadFromTheMiddleStartsThereAndKeepsToTheAskedLength() {
        val bytes = ByteArray(10) { it.toByte() }
        val upstream = FakeUpstream(bytes)
        val source = RangedReadDataSource(upstream, rangeBytes = 4)
        val spec = DataSpec.Builder()
            .setUri(Uri.parse("https://r1.example.invalid/videoplayback?clen=10"))
            .setPosition(3)
            .setLength(5)
            .build()
        assertEquals(5L, source.open(spec))
        assertArrayEquals(byteArrayOf(3, 4, 5, 6, 7), readAll(source))
        assertEquals(listOf(3L to 4L, 7L to 1L), upstream.opened)
    }

    @Test
    fun anAddressWithoutItsLengthIsPassedThrough() {
        val bytes = ByteArray(6) { it.toByte() }
        val upstream = FakeUpstream(bytes)
        val source = RangedReadDataSource(upstream, rangeBytes = 4)
        source.open(DataSpec(Uri.parse("https://example.invalid/file.mp4")))
        assertArrayEquals(bytes, readAll(source))
        assertEquals(listOf(0L to C.LENGTH_UNSET.toLong()), upstream.opened)
        assertNull(RangedReadDataSource.totalLength(Uri.parse("https://example.invalid/file.mp4?clen=0")))
    }

    private fun read(source: DataSource, address: String, position: Long, length: Long): ByteArray {
        source.open(DataSpec.Builder().setUri(Uri.parse(address)).setPosition(position).setLength(length).build())
        return readAll(source).also { source.close() }
    }

    @Test
    fun aRefusedAddressIsRemembered() {
        fun refusing(code: Int) = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long =
                throw HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), dataSpec, ByteArray(0))
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        fun open(address: String, code: Int) = assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            RangedReadDataSource(refusing(code), rangeBytes = 4).open(DataSpec(Uri.parse(address)))
        }
        val ended = "https://r1.example.invalid/videoplayback?clen=10&id=ended"
        val busy = "https://r1.example.invalid/videoplayback?clen=10&id=busy"
        open(ended, 403)
        open(busy, 503)
        assertTrue(RangedReadDataSource.wasRefused(ended))
        assertFalse("a server that is busy may answer later", RangedReadDataSource.wasRefused(busy))
    }

    @Test
    fun aStreamsOpeningIsReadOnce() {
        val bytes = ByteArray(StreamHeads.BYTES + 100) { it.toByte() }
        val address = "https://r1.example.invalid/videoplayback?clen=${bytes.size}&id=once"
        val upstream = FakeUpstream(bytes)
        fun source() = RangedReadDataSource(upstream, rangeBytes = 1_000_000, keepHead = true)
        assertArrayEquals(bytes, read(source(), address, 0L, C.LENGTH_UNSET.toLong()))
        assertEquals("the opening is a range of its own", listOf(0L to StreamHeads.BYTES.toLong(), StreamHeads.BYTES.toLong() to 100L), upstream.opened)
        upstream.opened.clear()
        assertArrayEquals(bytes.copyOfRange(10, 60), read(source(), address, 10L, 50L))
        assertTrue("a part of it needs no request", upstream.opened.isEmpty())
        val from = StreamHeads.BYTES - 10
        assertArrayEquals(bytes.copyOfRange(from, from + 30), read(source(), address, from.toLong(), 30L))
        assertEquals("what follows it does", listOf(StreamHeads.BYTES.toLong() to 20L), upstream.opened)
    }

    @Test
    fun anOpeningThatIsBeingReadIsWaitedFor() {
        val bytes = ByteArray(StreamHeads.BYTES) { (it * 3).toByte() }
        val address = "https://r1.example.invalid/videoplayback?clen=1000000&id=arriving"
        assertTrue(StreamHeads.announce(address))
        assertFalse("it is being read already", StreamHeads.announce(address))
        val reader = Thread { Thread.sleep(50L); StreamHeads.arrived(address, bytes) }.also { it.start() }
        val upstream = FakeUpstream(ByteArray(1_000_000))
        val source = RangedReadDataSource(upstream, rangeBytes = 1_000_000, keepHead = true)
        assertArrayEquals(bytes.copyOf(500), read(source, address, 0L, 500L))
        assertTrue(upstream.opened.isEmpty())
        reader.join()

        assertTrue("one that failed may be read again", StreamHeads.announce("$address&failed"))
        StreamHeads.arrived("$address&failed", null)
        assertNull(StreamHeads.await("$address&failed"))
        assertTrue(StreamHeads.announce("$address&failed"))
    }

    @Test
    fun theFirstOfSeveralOpeningsEndsTheWait() {
        val base = "https://r1.example.invalid/videoplayback?clen=1000000&id=several"
        val addresses = listOf("$base&a", "$base&b")
        addresses.forEach { StreamHeads.announce(it) }
        val reader = Thread { Thread.sleep(50L); StreamHeads.arrived(addresses[1], ByteArray(10)) }.also { it.start() }
        StreamHeads.awaitAny(addresses)
        reader.join()
        assertNull(StreamHeads.of(addresses[0]))
        assertEquals(10, StreamHeads.of(addresses[1])!!.size)
        val failed = listOf("$base&c", "$base&d")
        failed.forEach { StreamHeads.announce(it) }
        failed.forEach { StreamHeads.arrived(it, null) }
        StreamHeads.awaitAny(failed)
    }
}
