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

import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.play.PlayingBars
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * An audio processor that passes PCM through unchanged and measures it for the visualizer.
 *
 * The processor accepts 16-bit, 24-bit, 32-bit float and 32-bit integer PCM. Each input frame is
 * averaged to mono, and every fourth frame is analysed by a [BeatSpectrumAnalyzer]. The resulting
 * frames are published to [PlaybackVisualizer] under a source id that is registered on the first
 * configuration and released on reset. Analysis runs only while [SpicyPerformance.analyze] is true.
 * [PlayingBars] receives the same buffers.
 *
 * @param initialGain Initial visualizer gain, clamped to `[0, 1]`.
 */
@UnstableApi
class BeatVisualizerAudioProcessor(initialGain: Float) : BaseAudioProcessor() {
    private val analyzer = BeatSpectrumAnalyzer()
    private var channelCount = 0
    private var encoding = 0
    private var gain: Float = initialGain.coerceIn(0f, 1f)
    private var sourceId = 0L

    /** Sets the visualizer gain, clamped to `[0, 1]`, and applies it to the registered source. */
    fun setGain(value: Float) {
        gain = value.coerceIn(0f, 1f)
        PlayingBars.gain(this, gain)
        if (sourceId != 0L) {
            PlaybackVisualizer.INSTANCE.setSourceGain(sourceId, gain)
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.encoding !in supportedEncodings) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (sourceId == 0L) {
            sourceId = PlaybackVisualizer.INSTANCE.registerSource(gain)
        }
        encoding = inputAudioFormat.encoding
        channelCount = inputAudioFormat.channelCount
        PlayingBars.configure(this, inputAudioFormat.sampleRate, inputAudioFormat.channelCount, inputAudioFormat.encoding, gain)
        analyzer.configure(inputAudioFormat.sampleRate / ANALYSIS_DECIMATION)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        analyze(inputBuffer)
        val output = replaceOutputBuffer(remaining)
        output.put(inputBuffer)
        output.flip()
    }

    /**
     * Feeds [buffer] to [PlayingBars] and, while analysis is enabled, to the beat analyzer. The
     * buffer's position is not changed; analysis works on a duplicate.
     */
    private fun analyze(buffer: ByteBuffer) {
        val analyse = SpicyPerformance.analyze()
        PlayingBars.feed(this, buffer, analyse)
        // The battery saving modes leave out the beat analysis; the backgrounds that use it hold still then.
        if (!analyse || com.music.spotui.power.PowerMode.saving(null) || !PlaybackVisualizer.INSTANCE.isActiveObserver()) return
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val bytesPerSample = when (encoding) {
            ENCODING_PCM_16BIT -> 2
            ENCODING_PCM_24BIT -> 3
            ENCODING_PCM_FLOAT, ENCODING_PCM_32BIT -> 4
            else -> return
        }
        val frameBytes = bytesPerSample * channelCount
        while (view.remaining() >= frameBytes) {
            var sum = 0f
            for (channel in 0 until channelCount) {
                sum += readSample(view)
            }
            val frame = analyzer.push(sum / channelCount)
            val skip = frameBytes * (ANALYSIS_DECIMATION - 1)
            if (view.remaining() >= skip) {
                view.position(view.position() + skip)
            }
            if (frame != null && sourceId != 0L) {
                PlaybackVisualizer.INSTANCE.publish(sourceId, frame.levels, frame.beat, System.nanoTime())
            }
        }
    }

    /**
     * Reads one sample of the current encoding as a float in `[-1, 1]`. Infinite floats read as
     * silence, and unknown encodings return 0.
     */
    private fun readSample(buffer: ByteBuffer): Float {
        return when (encoding) {
            ENCODING_PCM_16BIT -> buffer.short / 32768f
            ENCODING_PCM_FLOAT -> {
                val value = buffer.float
                value.takeIf { abs(it) <= Float.MAX_VALUE }?.coerceIn(-1f, 1f) ?: 0f
            }
            ENCODING_PCM_32BIT -> buffer.int / 2.1474836E9f
            ENCODING_PCM_24BIT -> {
                val low = buffer.get().toInt() and 0xFF
                val middle = (buffer.get().toInt() and 0xFF) shl 8
                val high = buffer.get().toInt() shl 16
                (low or middle or high) / 8388608f
            }
            else -> 0f
        }
    }

    override fun onFlush() {
        super.onFlush()
        PlayingBars.flush(this)
        analyzer.reset()
        if (sourceId != 0L) {
            PlaybackVisualizer.INSTANCE.clearSource(sourceId)
        }
    }

    override fun onReset() {
        super.onReset()
        PlayingBars.release(this)
        analyzer.reset()
        if (sourceId != 0L) {
            PlaybackVisualizer.INSTANCE.unregisterSource(sourceId)
        }
        sourceId = 0L
        encoding = 0
        channelCount = 0
    }

    private companion object {
        private const val ENCODING_PCM_16BIT = 2
        private const val ENCODING_PCM_FLOAT = 4
        private const val ENCODING_PCM_24BIT = 21
        private const val ENCODING_PCM_32BIT = 22
        private const val ANALYSIS_DECIMATION = 4

        /** PCM encodings this processor can analyse: 16-bit, float, 24-bit and 32-bit integer. */
        val supportedEncodings: Set<Int> = setOf(ENCODING_PCM_16BIT, ENCODING_PCM_24BIT, ENCODING_PCM_32BIT, ENCODING_PCM_FLOAT)
    }
}
