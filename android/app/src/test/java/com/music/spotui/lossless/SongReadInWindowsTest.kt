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

package com.music.spotui.lossless

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A song is read and decoded through a small window, and its frames leave next to nothing for the garbage collector. */
class SongReadInWindowsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val rate = 44_100

    /** A tone with noise in 16 bits. */
    private fun sound(seconds: Int): Array<IntArray> {
        val random = Random(11)
        return Array(2) { ch ->
            IntArray(seconds * rate) { i -> (sin(2 * PI * (330 + 90 * ch) * i / rate) * 9_000 + random.nextInt(-900, 900)).toInt() }
        }
    }

    /** Position, size and samples of every frame that [file] gives. */
    private fun frames(file: SlidingBytes, config: AlacReader.Config): List<List<Any>> = buildList {
        AlacReader.decode(file, config) { frame ->
            add(listOf(frame.offset, frame.length, frame.blockSize) + frame.samples.map { it.copyOf(frame.blockSize).contentHashCode() })
            true
        }
    }

    @Test
    fun aSmallWindowGivesTheSameFrames() {
        val samples = sound(seconds = 3)
        for (bytes in listOf(SyntheticAlac.fragmented(samples, rate, 16), SyntheticAlac.regular(samples, rate, 16))) {
            val config = AlacReader.config(bytes)!!
            for (length in listOf(bytes.size, bytes.size / 2, bytes.size - 1)) {
                val whole = frames(SlidingBytes(length.toLong(), window = length) { at, into, offset, count -> copy(bytes, at, into, offset, count) }, config)
                assertTrue("frames of $length bytes", whole.size > 10)
                // The reads themselves come in pieces as well, as from a file of the playback cache.
                val pieces = SlidingBytes(length.toLong(), window = 20_000) { at, into, offset, count -> copy(bytes, at, into, offset, minOf(count, 7_000)) }
                assertEquals(whole, frames(pieces, config))
                assertTrue("the window stays small: ${pieces.bytes.size}", pieces.bytes.size <= 20_000)
            }
        }
    }

    @Test
    fun aStreamThatIsRemovedWhileItIsReadCountsAsCut() {
        val bytes = SyntheticAlac.fragmented(sound(seconds = 3), rate, 16)
        var reads = 0
        val file = SlidingBytes(bytes.size.toLong(), window = 20_000) { at, into, offset, count ->
            if (++reads > 4) -1 else copy(bytes, at, into, offset, count)
        }
        val found = frames(file, AlacReader.config(bytes)!!)
        assertTrue(found.isNotEmpty())
        assertTrue(file.cut)
        assertEquals("nothing more is asked for", 5, reads)

        val outcome = LosslessCheck.checkPrefix(
            available = bytes.size.toLong(), total = bytes.size.toLong(), skipSeconds = 0.0, known = { null },
            readRange = { at, into, offset, count -> if (at > 0) -1 else copy(bytes, at, into, offset, minOf(count, 9_000)) },
            read = { bytes.copyOf(it) },
        )
        assertTrue("the check asks for another try", outcome.retry)
        assertEquals(null, outcome.result)
    }

    @Test
    fun framesLeaveNoGarbage() {
        assumeTrue(allocated() > 0)
        val seconds = 60
        val alac = SyntheticAlac.fragmented(sound(seconds), rate, 16)
        val source = folder.newFile("song.m4a").also { it.writeBytes(alac) }
        val target = folder.newFile("song.flac")
        val pcm = seconds * rate * 2L * Int.SIZE_BYTES

        // Two windows of 1 MB, the buffers of the encoder, and little for each packet.
        val converted = garbage { assertNotNull(AlacToFlac.convert(source, target)) }
        assertTrue("a conversion made ${converted / 1024} KB, its samples are ${pcm / 1024} KB", converted < 5 shl 20)

        val check = garbage {
            val info = AlacReader.streamInfo(alac)
            LosslessAnalysis.analyseAlac(SlidingBytes.of(alac), AlacReader.config(alac), info, maxSeconds = 40.0)
        }
        assertTrue("the check of ALAC made ${check / 1024} KB", check < 4 shl 20)

        val flac = target.readBytes()
        val streamed = garbage {
            var position = 0
            LosslessAnalysis.analyseChunked(0.0, 40.0, FlacReader.streamInfo(flac), readNext = { into, offset, count ->
                copy(flac, position.toLong(), into, offset, count).also { if (it > 0) position += it }
            })
        }
        assertTrue("the check of FLAC made ${streamed / 1024} KB", streamed < 4 shl 20)
    }

    private fun copy(from: ByteArray, at: Long, into: ByteArray, offset: Int, count: Int): Int {
        val take = minOf(count.toLong(), from.size - at).toInt()
        if (take <= 0) return -1
        from.copyInto(into, offset, at.toInt(), at.toInt() + take)
        return take
    }

    private fun garbage(work: () -> Unit): Long {
        work()
        val before = allocated()
        work()
        return allocated() - before
    }

    /** Bytes that this thread has allocated so far, or 0 when the runtime does not count them. */
    private fun allocated(): Long = try {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        Class.forName("com.sun.management.ThreadMXBean")
            .getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
            .invoke(bean, Thread.currentThread().id) as Long
    } catch (_: ReflectiveOperationException) {
        0L
    }
}
