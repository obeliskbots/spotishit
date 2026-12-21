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
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Media3 [AudioProcessor] that shapes a song's sound during a transition: a Biquad low-pass or
 * high-pass filter, an echo, and a tape stop.
 *
 * - [enabled], [cutoffFrequencyHz] and [filterType] control the filter at runtime.
 * - [setEcho] starts an echo with the given delay; [echoSend] and [echoDry] set how much of the
 *   song enters the echo and how much is heard directly, so the song can stop while its echo
 *   carries on.
 * - [rate] slows the song down for a tape stop: below 1 the output is read from the recent
 *   past more slowly than it arrives, so it falls in speed and pitch. The output always has as
 *   many frames as the input, so the player's position stays correct.
 * - [clearEffects] ends the echo and the tape stop.
 * - With everything off the audio passes through unchanged. Supports PCM 16-bit mono and stereo.
 */
@UnstableApi
class CrossfadeFilterAudioProcessor(
    private val canActivate: () -> Boolean = { true },
) : BaseAudioProcessor() {

    @Volatile
    var enabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                // The filter's state is used by the playback thread, so it is cleared there, at
                // the start of the next buffer, rather than by the thread that turns it off.
                if (!value) filterResetPending = true
            }
        }

    @Volatile
    private var filterResetPending = false

    @Volatile
    var cutoffFrequencyHz: Float = 20000f
        set(value) {
            if (field != value) {
                field = value
                coefficientsDirty = true
            }
        }

    @Volatile
    var filterType: BiquadFilter.FilterType = BiquadFilter.FilterType.LOW_PASS
        set(value) {
            if (field != value) {
                field = value
                coefficientsDirty = true
            }
        }

    /** Share of the song that enters the echo, 0 to 1. */
    @Volatile
    var echoSend: Float = 0f

    /** Share of the song heard directly while the echo runs, 0 to 1. */
    @Volatile
    var echoDry: Float = 1f

    /** Playback rate for the tape stop: 1 is normal speed, 0 stopped. */
    @Volatile
    var rate: Float = 1f

    @Volatile
    private var echoOn = false

    @Volatile
    private var echoDelayMs = 400.0

    @Volatile
    private var echoFeedback = 0.55f

    private val filter = BiquadFilter()

    @Volatile
    private var coefficientsDirty = true

    private var sampleRate = 0
    private var channelCount = 0

    // Echo: one delay line per channel, with a gentle low-pass in the feedback path so each
    // repeat is a little darker than the one before.
    private var echoLines: Array<FloatArray> = emptyArray()
    private var echoIndex = 0
    private var echoLow = FloatArray(2)
    private var echoLowCoefficient = 0f

    // Tape stop: the most recent audio, read back at [rate].
    private var history: Array<FloatArray> = emptyArray()
    private var historyWrite = 0
    private var historyLag = 0.0

    private val frame = FloatArray(2)

    /**
     * Starts an echo of [delayMs] (kept between 60 and 1000 ms) whose repeats fall by
     * [feedback] each time.
     */
    fun setEcho(delayMs: Double, feedback: Float) {
        echoDelayMs = delayMs.coerceIn(60.0, 1000.0)
        echoFeedback = feedback.coerceIn(0f, 0.85f)
        echoOn = true
    }

    /** Ends the echo and the tape stop and restores the direct sound. */
    fun clearEffects() {
        echoOn = false
        echoSend = 0f
        echoDry = 1f
        rate = 1f
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!enabled && !canActivate()) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        coefficientsDirty = true
        return inputAudioFormat
    }

    // NOTE: do NOT override isActive() to true — onConfigure returns NOT_SET for
    // non-16-bit input (e.g. 24-bit hi-res FLAC), and claiming to be active with an
    // unset format broke the audio pipeline: lossless downloads played silently.
    // BaseAudioProcessor's isActive() correctly deactivates us so such streams
    // bypass the filter and reach the sink untouched.

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        if (filterResetPending) {
            filterResetPending = false
            filter.reset()
        }

        val filtering = enabled
        val echo = echoOn
        val braking = rate < 0.999f || historyLag > 0.0
        if ((!filtering && !echo && !braking) || sampleRate == 0 || channelCount !in 1..2) {
            val output = replaceOutputBuffer(remaining)
            if (inputBuffer !== output) output.put(inputBuffer) else copyBuffer(inputBuffer, output, remaining)
            output.flip()
            return
        }

        if (filtering && coefficientsDirty) {
            filter.updateCoefficients(
                cutoffHz = cutoffFrequencyHz,
                sampleRate = sampleRate,
                type = filterType,
            )
            coefficientsDirty = false
        }
        if (echo) ensureEcho() else if (echoLines.isNotEmpty()) releaseEcho()
        if (braking) ensureHistory()

        val output = replaceOutputBuffer(remaining)
        inputBuffer.order(ByteOrder.nativeOrder())
        val channels = channelCount
        val frameBytes = 2 * channels
        val send = echoSend
        val dry = echoDry
        val feedback = echoFeedback
        val delayFrames = (echoDelayMs * sampleRate / 1000.0).roundToInt().coerceIn(1, if (echoLines.isEmpty()) 1 else echoLines[0].size - 1)
        val speed = rate.coerceIn(0f, 1f).toDouble()
        val scale = 1f / Short.MAX_VALUE

        while (inputBuffer.remaining() >= frameBytes) {
            for (c in 0 until channels) frame[c] = inputBuffer.short * scale
            if (filtering) {
                if (channels == 1) {
                    frame[0] = filter.processSampleMono(frame[0].toDouble()).toFloat()
                } else {
                    filter.processStereoInPlace(frame[0].toDouble(), frame[1].toDouble())
                    frame[0] = filter.stereoOutLeft.toFloat()
                    frame[1] = filter.stereoOutRight.toFloat()
                }
            }
            if (echo && echoLines.isNotEmpty()) {
                val size = echoLines[0].size
                val read = (echoIndex - delayFrames + size) % size
                for (c in 0 until channels) {
                    val line = echoLines[c]
                    val repeat = line[read]
                    val low = echoLow[c] + echoLowCoefficient * (repeat - echoLow[c])
                    echoLow[c] = low
                    line[echoIndex] = send * frame[c] + feedback * low
                    frame[c] = dry * frame[c] + ECHO_LEVEL * repeat
                }
                echoIndex = (echoIndex + 1) % size
            }
            if (braking && history.isNotEmpty()) brake(channels, speed)
            for (c in 0 until channels) output.putShort((frame[c].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
        }

        output.flip()
    }

    /**
     * Writes the current frame into the history and replaces it with the frame [historyLag]
     * frames back, read with linear interpolation. The lag grows by 1 - [speed] per frame and is
     * kept within the history, so audio older than that is skipped.
     */
    private fun brake(channels: Int, speed: Double) {
        val size = history[0].size
        for (c in 0 until channels) history[c][historyWrite] = frame[c]
        if (speed >= 0.999) {
            // The tape stop has ended (a cancelled blend): play the current audio again.
            historyLag = 0.0
        } else {
            historyLag = (historyLag + (1.0 - speed)).coerceAtMost(size - 2.0)
            val position = historyWrite - historyLag
            val base = floor(position)
            val fraction = (position - base).toFloat()
            val first = ((base.toInt() % size) + size) % size
            val second = (first + 1) % size
            for (c in 0 until channels) {
                val line = history[c]
                frame[c] = line[first] + (line[second] - line[first]) * fraction
            }
        }
        historyWrite = (historyWrite + 1) % size
    }

    private fun ensureEcho() {
        val frames = (sampleRate * MAX_ECHO_SECONDS).roundToInt() + 2
        if (echoLines.size == channelCount && echoLines[0].size == frames) return
        echoLines = Array(channelCount) { FloatArray(frames) }
        echoIndex = 0
        echoLow = FloatArray(2)
        echoLowCoefficient = (1.0 - exp(-2.0 * PI * ECHO_TONE_HZ / sampleRate)).toFloat()
    }

    private fun releaseEcho() {
        echoLines = emptyArray()
        echoIndex = 0
    }

    private fun ensureHistory() {
        val frames = (sampleRate * MAX_BRAKE_SECONDS).roundToInt() + 4
        if (history.size == channelCount && history[0].size == frames) return
        history = Array(channelCount) { FloatArray(frames) }
        historyWrite = 0
        historyLag = 0.0
    }

    private fun copyBuffer(src: ByteBuffer, dst: ByteBuffer, size: Int) {
        if (src === dst) {
            dst.position(0)
            dst.limit(size)
            return
        }
        val oldLimit = src.limit()
        src.limit(src.position() + size)
        dst.put(src)
        src.limit(oldLimit)
    }

    override fun onFlush() {
        super.onFlush()
        filter.reset()
        // A seek or format change starts the effects' memory again, so no audio from before it
        // is repeated.
        echoLines.forEach { it.fill(0f) }
        echoLow.fill(0f)
        history.forEach { it.fill(0f) }
        historyLag = 0.0
    }

    override fun onReset() {
        super.onReset()
        enabled = false
        cutoffFrequencyHz = 20000f
        filterType = BiquadFilter.FilterType.LOW_PASS
        filter.reset()
        clearEffects()
        echoLines = emptyArray()
        history = emptyArray()
        historyLag = 0.0
    }

    private companion object {
        /** Level of the echo repeats against the direct sound. */
        const val ECHO_LEVEL = 0.8f
        /** Corner of the low-pass in the echo's feedback path. */
        const val ECHO_TONE_HZ = 3_200.0
        const val MAX_ECHO_SECONDS = 1.0
        /** Longest lag the tape stop can build up. */
        const val MAX_BRAKE_SECONDS = 2.5
    }
}
