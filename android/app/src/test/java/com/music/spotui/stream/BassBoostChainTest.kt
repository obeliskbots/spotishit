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

package com.music.spotui.stream

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Plays test tones through the player's own [SoundProcessor] with the Bass boosted effect and
 * with the equalizer's Bass boost slider, the two ways a listener turns the bass boost on, and
 * measures the bass against the mids at the processor's output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 34], application = Application::class)
class BassBoostChainTest {
    private val rate = 48_000
    private val savedConfig = SoundFx.config
    private val savedFx = SoundFx.fx

    @After
    fun restore() {
        SoundFx.config = savedConfig
        SoundFx.fx = savedFx
    }

    /** RMS gain in dB of a stereo float sine at [hz] through a fresh processor. */
    private fun gainDb(hz: Double, amplitude: Double): Double {
        val processor = SoundProcessor()
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        var input = 0.0
        var output = 0.0
        var n = 0
        repeat(10) { block ->
            val frames = rate / 10
            val buffer = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
            val sent = DoubleArray(frames)
            for (i in 0 until frames) {
                val x = amplitude * sin(2 * PI * hz * n++ / rate)
                sent[i] = x
                buffer.putFloat(x.toFloat()); buffer.putFloat(x.toFloat())
            }
            buffer.flip()
            processor.queueInput(buffer)
            val out = processor.output.order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val left = out.float
                out.float
                if (block >= 5) { input += sent[i] * sent[i]; output += left * left }
            }
        }
        return 10 * log10(output / input)
    }

    @Test
    fun bassBoostedEffectRaisesTheBassAtTheProcessorOutput() {
        SoundFx.config = SoundConfig(false, FloatArray(EqualizerPresets.BANDS.size), 0f, 0f, false, 0f, 0, -14f)
        SoundFx.fx = SoundEffect(SoundScenes.VALUES[SoundScenes.indexOf("Bass boosted")])
        val difference = gainDb(60.0, 0.05) - gainDb(1000.0, 0.05)
        assertTrue("Bass boosted: 60 Hz over 1 kHz by $difference dB", difference >= 9)
    }

    @Test
    fun equalizerBassSliderRaisesTheBassAtTheProcessorOutput() {
        SoundFx.fx = SoundEffect.OFF
        SoundFx.config = SoundConfig(true, FloatArray(EqualizerPresets.BANDS.size), 0f, EqualizerPresets.PRESET_BASS_DB, false, 0f, 0, -14f)
        val difference = gainDb(60.0, 0.05) - gainDb(1000.0, 0.05)
        assertTrue("Equalizer bass: 60 Hz over 1 kHz by $difference dB", difference >= 6)
    }

    @Test
    fun withNothingOnTheBassIsUntouched() {
        SoundFx.fx = SoundEffect.OFF
        SoundFx.config = SoundConfig(false, FloatArray(EqualizerPresets.BANDS.size), 0f, 0f, false, 0f, 0, -14f)
        val difference = gainDb(60.0, 0.05) - gainDb(1000.0, 0.05)
        assertTrue("no boost: $difference dB", kotlin.math.abs(difference) < 0.2)
    }
}
