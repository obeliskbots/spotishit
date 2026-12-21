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
package com.music.spotui.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BitPerfectWidenerTest {
    private val input = shortArrayOf(1, -1, Short.MAX_VALUE, Short.MIN_VALUE)

    @After
    fun reset() = BitPerfect.setOutputEncodingForThisThread(C.ENCODING_PCM_16BIT)

    private fun run(encoding: Int): ByteBuffer {
        BitPerfect.setOutputEncodingForThisThread(encoding)
        val widener = BitPerfectWidener()
        widener.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        widener.flush()
        val buffer = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.nativeOrder())
        input.forEach { buffer.putShort(it) }
        buffer.flip()
        widener.queueInput(buffer)
        return widener.output.order(ByteOrder.LITTLE_ENDIAN)
    }

    @Test
    fun twentyFourBitKeepsTheSixteenBitsOnTop() {
        val out = run(C.ENCODING_PCM_24BIT)
        for (sample in input) {
            val value = (out.get().toInt() and 0xff) or ((out.get().toInt() and 0xff) shl 8) or (out.get().toInt() shl 16)
            assertEquals(sample.toInt() shl 8, value)
        }
    }

    @Test
    fun thirtyTwoBitAndFloatAreExact() {
        val wide = run(C.ENCODING_PCM_32BIT)
        for (sample in input) assertEquals(sample.toInt() shl 16, wide.int)
        val float = run(C.ENCODING_PCM_FLOAT)
        for (sample in input) assertEquals(sample.toInt(), Math.round(float.float * 32768f))
    }

    @Test
    fun sixteenBitMixerLeavesTheStepOff() {
        BitPerfect.setOutputEncodingForThisThread(C.ENCODING_PCM_16BIT)
        val widener = BitPerfectWidener()
        widener.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        widener.flush()
        assertFalse(widener.isActive)
    }
}
