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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The last step of the player's audio chain while a bit-perfect USB mixer is in use.
 *
 * Many USB DACs offer their bit-perfect mode only for 24-bit or 32-bit samples, while the player
 * writes 16-bit samples. Bit-perfect playback needs the player's output to match the mixer's
 * format exactly, so this step widens each 16-bit sample to the mixer's format without changing
 * its value: the 16 bits become the top bits of a 24-bit or 32-bit sample and the rest are zero,
 * or the sample is divided by 32768 for a floating-point mixer, which is exact as well. The DAC
 * therefore receives the same 16-bit signal it would receive in a 16-bit mode.
 *
 * The format is chosen by [BitPerfect] for the song being configured on the same playback thread
 * ([BitPerfect.outputEncodingForThisThread]); with no bit-perfect mixer the step is inactive.
 */
@UnstableApi
class BitPerfectWidener : BaseAudioProcessor() {
    private var target = C.ENCODING_PCM_16BIT

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val wanted = BitPerfect.outputEncodingForThisThread()
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || wanted !in WIDENED) {
            target = C.ENCODING_PCM_16BIT
            return AudioProcessor.AudioFormat.NOT_SET
        }
        target = wanted
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, wanted)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val samples = inputBuffer.remaining() / 2
        if (samples == 0) return
        val output = replaceOutputBuffer(samples * bytesPerSample(target))
        inputBuffer.order(ByteOrder.nativeOrder())
        output.order(ByteOrder.nativeOrder())
        when (target) {
            C.ENCODING_PCM_24BIT -> repeat(samples) {
                // Packed 24-bit samples are three bytes in the platform's byte order (low first on
                // Android devices): a zero low byte, then the 16-bit sample.
                val value = inputBuffer.short.toInt()
                output.put(0)
                output.put(value.toByte())
                output.put((value shr 8).toByte())
            }
            C.ENCODING_PCM_32BIT -> repeat(samples) { output.putInt(inputBuffer.short.toInt() shl 16) }
            C.ENCODING_PCM_FLOAT -> repeat(samples) { output.putFloat(inputBuffer.short / 32768f) }
        }
        output.flip()
    }

    companion object {
        /** The mixer formats this step can widen 16-bit samples to. */
        val WIDENED = setOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)

        internal fun bytesPerSample(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 2
        }
    }
}

/**
 * The player's audio chain with [last] after every other step, including the speed step, which
 * accepts 16-bit samples only. Everything else is answered by [chain].
 */
@UnstableApi
class ChainWithLastStep(private val chain: AudioProcessorChain, private val last: AudioProcessor) : AudioProcessorChain {
    private val processors: Array<AudioProcessor> = chain.audioProcessors + last

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters =
        chain.applyPlaybackParameters(playbackParameters)

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = chain.applySkipSilenceEnabled(skipSilenceEnabled)

    override fun getMediaDuration(playoutDuration: Long): Long = chain.getMediaDuration(playoutDuration)

    override fun getSkippedOutputFrameCount(): Long = chain.skippedOutputFrameCount
}
