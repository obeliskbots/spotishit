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

import java.io.ByteArrayOutputStream
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A FLAC file read in pieces must give the frames and the verdict of the file read at once. */
class FlacInPiecesTest {
    private val rate = 96_000

    /** Noise and a tone in 24 bits, with a silent stretch, so that the frames differ much in size. */
    private fun encode(seconds: Int, block: Int, picture: ByteArray?): ByteArray {
        val random = Random(7)
        val count = seconds * rate
        val samples = Array(2) { ch ->
            IntArray(count) { i ->
                if (i in count / 3..count / 3 + rate) 0
                else (sin(2 * PI * (220 + 110 * ch) * i / rate) * 3_000_000 + random.nextGaussian() * 400_000).toInt()
            }
        }
        val out = ByteArrayOutputStream()
        val pictures = listOfNotNull(picture?.let { FlacEncoder.Picture("image/jpeg", it) })
        val encoder = FlacEncoder(out, rate, 2, 24, block, pictures = pictures)
        encoder.write(samples, count, 0)
        val info = encoder.finish()
        return out.toByteArray().also { System.arraycopy(info, 0, it, FlacEncoder.STREAMINFO_OFFSET.toInt(), info.size) }
    }

    private fun reader(bytes: ByteArray, from: Int, random: Random): (ByteArray, Int, Int) -> Int {
        var pos = from
        return { into, offset, length ->
            val take = minOf(length, bytes.size - pos, 1 + random.nextInt(300_000))
            if (take <= 0) -1 else {
                System.arraycopy(bytes, pos, into, offset, take)
                pos += take
                take
            }
        }
    }

    private fun framesOf(read: ((FlacReader.Frame) -> Boolean) -> Unit): List<List<Int>> = buildList {
        read { frame -> add(listOf(frame.length, frame.blockSize, frame.wastedBits, frame.samples.contentDeepHashCode())) }
    }

    @Test
    fun thePiecesGiveTheSameFramesAndTheSameVerdict() {
        // A picture full of bytes that look like the start of a frame lies before the audio.
        val picture = ByteArray(300_000) { if (it % 2 == 0) 0xFF.toByte() else 0xF8.toByte() }
        for ((block, cover) in listOf(4_096 to picture, 16_384 to null, 65_535 to null)) {
            val bytes = encode(seconds = 24, block = block, picture = cover)
            val info = FlacReader.streamInfo(bytes)!!
            assertTrue("larger than several pieces: ${bytes.size}", bytes.size > 4 * 1024 * 1024)
            for (from in listOf(0, bytes.size / 4)) {
                val whole = framesOf { sink -> FlacReader.decode(bytes, from, bytes.size, info, sink) }
                val pieces = framesOf { sink -> FlacReader.decodeChunked(info, readNext = reader(bytes, from, Random(block.toLong())), sink = sink) }
                assertTrue(whole.size > 10)
                assertEquals(whole, pieces)

                val once = LosslessAnalysis.analyse(bytes, bytes.size, 2.0, 15.0, info, from)
                val streamed = LosslessAnalysis.analyseChunked(2.0, 15.0, info, reader(bytes, from, Random(3)))
                assertEquals(once.verdict, streamed.verdict)
                assertEquals(once.report.toString(), streamed.report.toString())
            }
        }
    }
}
