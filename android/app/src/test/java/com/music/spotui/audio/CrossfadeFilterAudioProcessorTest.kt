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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CrossfadeFilterAudioProcessorTest {
    private fun processor(): CrossfadeFilterAudioProcessor {
        val fx = CrossfadeFilterAudioProcessor { true }
        fx.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        fx.flush()
        return fx
    }

    private fun run(fx: CrossfadeFilterAudioProcessor, samples: ShortArray): ShortArray {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { buffer.putShort(it) }
        buffer.flip()
        fx.queueInput(buffer)
        val out = fx.output.order(ByteOrder.nativeOrder())
        return ShortArray(out.remaining() / 2) { out.short }
    }

    @Test
    fun withNothingOnTheSoundPassesThrough() {
        val input = ShortArray(500) { (it * 37 % 20_000 - 10_000).toShort() }
        val out = run(processor(), input)
        assertTrue(out.contentEquals(input))
    }

    @Test
    fun theEchoRepeatsTheSoundAfterItsDelay() {
        val fx = processor()
        fx.setEcho(100.0, 0.5f)
        fx.echoSend = 1f
        fx.echoDry = 1f
        val input = ShortArray(10_000)
        input[0] = 20_000
        val out = run(fx, input)
        assertEquals(input.size, out.size)
        assertEquals(20_000.0, out[0].toDouble(), 2.0)
        // 100 ms at 48 kHz is 4800 frames; the first repeat is at 0.8 of the sound.
        assertEquals(16_000.0, out[4_800].toDouble(), 2.0)
        assertEquals(0, out[2_400].toInt())
    }

    @Test
    fun theTapeStopKeepsTheLengthAndFallsBehind() {
        val fx = processor()
        fx.rate = 0.5f
        val input = ShortArray(4_000) { (it * 5).toShort() }
        val out = run(fx, input)
        assertEquals(input.size, out.size)
        // At half speed the output has covered about half of the input.
        assertEquals(input[2_000].toDouble(), out[3_999].toDouble(), 10.0)
        // Back at normal speed it plays the current sound again.
        fx.clearEffects()
        val next = run(fx, ShortArray(10) { 1_000 })
        assertEquals(1_000, next[9].toInt())
    }
}
