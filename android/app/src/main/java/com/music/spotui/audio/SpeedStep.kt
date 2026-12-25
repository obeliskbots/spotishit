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

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Sets the speed and pitch of the sound with Media3's [SonicAudioProcessor], and joins what comes before
 * and after a change of them.
 *
 * For a change the player ends the stream of samples and starts another one. Sonic works with pieces of
 * two periods of the sound and fills the last ones up with silence, which is heard as a click. This step
 * gives Sonic a likely continuation instead: the last period of the sound, repeated. What was asked for
 * is played to the end, and the first moment of what follows is blended with the continuation, at the
 * place where the two fit best.
 */
@OptIn(UnstableApi::class)
class SpeedStep : AudioProcessor {
    private val sonic = SonicAudioProcessor()
    private var speed = 1f

    /** The format and speed since the last flush. */
    private var format = AudioFormat.NOT_SET
    private var pendingFormat = AudioFormat.NOT_SET
    private var running = 1f
    private var stretching = false

    /** Whether samples are only handed on, because the speed is normal again and a join is left to do. */
    private var handingOn = false

    /** The frames that went into and came out of Sonic since the last flush. */
    private var framesIn = 0L
    private var framesOut = 0L

    /** The latest input. */
    private val past = Bytes()

    /** Sound that would have gone on after the last sample, to blend into what follows a change. */
    private var lead = FloatArray(0)

    /** The first sound after a change, until there is enough of it to blend. */
    private val opening = Bytes()

    /** How many frames more than the speed asks for the joins have added; the next ones make up for it. */
    private var surplus = 0

    private var ended = false
    private var goesOn = false
    private var output: ByteBuffer = AudioProcessor.EMPTY_BUFFER

    /** Sets speed and pitch from the next flush. When all sound before it was played out, the same sound goes on. */
    fun set(parameters: PlaybackParameters) {
        speed = parameters.speed
        sonic.setSpeed(parameters.speed)
        sonic.setPitch(parameters.pitch)
        goesOn = ended
    }

    /** How much of the song [playoutUs] of sound is. */
    fun mediaDuration(playoutUs: Long): Long = if (sonic.isActive) sonic.getMediaDuration(playoutUs) else playoutUs

    override fun getDurationAfterProcessorApplied(durationUs: Long): Long =
        if (sonic.isActive) sonic.getDurationAfterProcessorApplied(durationUs) else durationUs

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        pendingFormat = inputAudioFormat
        return sonic.configure(inputAudioFormat)
    }

    override fun isActive(): Boolean = sonic.isActive || handingOn

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (!goesOn || format != pendingFormat) {
            lead = FloatArray(0)
            past.clear()
            surplus = 0
        }
        format = pendingFormat
        running = speed
        sonic.flush(streamMetadata)
        stretching = sonic.isActive
        handingOn = !stretching && lead.isNotEmpty()
        framesIn = 0
        framesOut = 0
        opening.clear()
        output = AudioProcessor.EMPTY_BUFFER
        ended = false
        goesOn = false
    }

    override fun reset() {
        flush(AudioProcessor.StreamMetadata.DEFAULT)
        sonic.reset()
        format = AudioFormat.NOT_SET
        pendingFormat = AudioFormat.NOT_SET
        speed = 1f
        running = 1f
        stretching = false
        handingOn = false
    }

    // ---- The samples ----

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        past.add(inputBuffer.duplicate())
        past.keepLast(frames(PAST_MS) * format.bytesPerFrame)
        if (stretching) {
            framesIn += inputBuffer.remaining() / format.bytesPerFrame
            sonic.queueInput(inputBuffer)
        } else {
            opening.add(inputBuffer)
        }
    }

    override fun getOutput(): ByteBuffer {
        if (stretching && !ended) {
            val stretched = sonic.output
            framesOut += stretched.remaining() / format.bytesPerFrame
            if (lead.isEmpty()) return stretched
            opening.add(stretched)
        }
        if (!ended && opening.size > 0 && (lead.isEmpty() || opening.size >= frames(SHIFT_MS + BLEND_MS) * format.bytesPerFrame)) release()
        return output.also { output = AudioProcessor.EMPTY_BUFFER }
    }

    override fun queueEndOfStream() {
        if (ended) return
        var continuation = FloatArray(0)
        if (stretching) {
            val rest = Bytes().apply { add(sonic.output) }
            // Sonic has as many frames left to give as the speed asks for, and then the continuation.
            val due = (framesIn / running).toDouble().roundToLong() - framesOut
            val more = continuation()
            if (more != null) sonic.queueInput(more)
            sonic.queueEndOfStream()
            while (!sonic.isEnded) rest.add(sonic.output)
            if (more != null) {
                val real = due.coerceIn(0, (rest.size / format.bytesPerFrame).toLong()).toInt()
                surplus += (real - due).toInt()
                continuation = rest.samples(real, frames(SHIFT_MS + BLEND_MS))
                rest.keepFirst(real * format.bytesPerFrame)
            }
            opening.add(rest.buffer())
        }
        release()
        lead = continuation
        ended = true
    }

    override fun isEnded(): Boolean = ended && !output.hasRemaining()

    /** Hands on what waits in [opening], joined to the sound before the last change. */
    private fun release() {
        if (lead.isNotEmpty() && opening.size > 0) join()
        lead = FloatArray(0)
        val left = output
        output = if (left.hasRemaining()) Bytes().apply { add(left); add(opening.buffer()) }.copy() else opening.copy()
        opening.clear()
    }

    // ---- The join ----

    /**
     * Blends the start of [opening] with [lead]. The sound after the change may begin a little later or
     * earlier, which adds or leaves out less than a period, so that the two waves run alike.
     */
    private fun join() {
        val channels = format.channelCount
        val next = opening.samples(0, opening.size / format.bytesPerFrame)
        val blend = minOf(frames(BLEND_MS), next.size / channels, lead.size / channels)
        val most = frames(SHIFT_MS)
        val later = minOf(most, lead.size / channels - blend, maxOf(0, most - surplus))
        val earlier = minOf(most, next.size / channels - blend, maxOf(0, most + surplus))
        var shift = 0
        var best = likeness(next, 0, blend)
        for (candidate in -earlier..later) {
            // Of places that fit alike, as in a steady tone, the nearest one is taken.
            val fits = likeness(next, candidate, blend) - FAR_MALUS * abs(candidate) / most
            if (fits > best) {
                best = fits
                shift = candidate
            }
        }
        surplus += shift
        val held = maxOf(shift, 0)
        val left = maxOf(-shift, 0)
        val start = Bytes()
        val mixed = FloatArray((held + blend) * channels) { i ->
            val frame = i / channels - held
            if (frame < 0) lead[i] else {
                val share = (frame + 1f) / (blend + 1)
                lead[i] * (1 - share) + next[(left + frame) * channels + i % channels] * share
            }
        }
        start.addSamples(mixed)
        start.add(opening.buffer().apply { position((left + blend) * format.bytesPerFrame) })
        opening.clear()
        opening.add(start.buffer())
    }

    /** How alike [lead] and [next] are over [length] frames when [next] begins [shift] frames later, from -1 to 1. */
    private fun likeness(next: FloatArray, shift: Int, length: Int): Float {
        val channels = format.channelCount
        return likeness(lead, maxOf(shift, 0) * channels, next, maxOf(-shift, 0) * channels, length * channels)
    }

    private fun likeness(a: FloatArray, fromA: Int, b: FloatArray, fromB: Int, length: Int): Float {
        var both = 0f
        var first = 0f
        var second = 0f
        for (i in 0 until length) {
            val x = a[fromA + i]
            val y = b[fromB + i]
            both += x * y
            first += x * x
            second += y * y
        }
        val scale = sqrt(first * second)
        return if (scale > SILENCE) both / scale else 0f
    }

    /** The last period of [past], repeated for as long as Sonic needs to end within it, or null when too little is known. */
    private fun continuation(): ByteBuffer? {
        val channels = format.channelCount
        val window = frames(BLEND_MS)
        val longest = frames(LONGEST_PERIOD_MS)
        val known = past.size / format.bytesPerFrame
        if (known < window + longest) return null
        val sound = past.samples(0, known)
        var period = longest
        var best = -1f
        for (candidate in frames(SHORTEST_PERIOD_MS)..longest) {
            val fits = likeness(sound, (known - window) * channels, sound, (known - window - candidate) * channels, window * channels)
            if (fits > best) {
                best = fits
                period = candidate
            }
        }
        val length = ceil(running * frames(SHIFT_MS + BLEND_MS)).toInt() + 4 * format.sampleRate / LOWEST_HZ
        val from = (known - period) * channels
        return Bytes().apply { addSamples(FloatArray(length * channels) { sound[from + it % (period * channels)] }) }.buffer()
    }

    private fun frames(ms: Int): Int = format.sampleRate * ms / 1000

    /** Samples in the format of the stream, as many as were added. */
    private inner class Bytes {
        private var data = ByteArray(0)
        var size = 0
            private set

        fun clear() {
            size = 0
        }

        fun add(from: ByteBuffer) {
            val count = from.remaining()
            if (size + count > data.size) data = data.copyOf(maxOf(size + count, data.size * 2))
            from.get(data, size, count)
            size += count
        }

        fun keepFirst(bytes: Int) {
            size = minOf(size, bytes)
        }

        fun keepLast(bytes: Int) {
            if (size <= bytes) return
            System.arraycopy(data, size - bytes, data, 0, bytes)
            size = bytes
        }

        /** The content itself; it is valid until this changes. */
        fun buffer(): ByteBuffer = ByteBuffer.wrap(data, 0, size).slice().order(ByteOrder.nativeOrder())

        fun copy(): ByteBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).apply {
            put(data, 0, size)
            flip()
        }

        /** Up to [count] frames from the frame [from]. */
        fun samples(from: Int, count: Int): FloatArray {
            val frames = minOf(count, size / format.bytesPerFrame - from).coerceAtLeast(0)
            val bytes = buffer().apply { position(from * format.bytesPerFrame) }
            val floats = format.encoding == C.ENCODING_PCM_FLOAT
            return FloatArray(frames * format.channelCount) { if (floats) bytes.float else bytes.short / 32768f }
        }

        fun addSamples(samples: FloatArray) {
            val floats = format.encoding == C.ENCODING_PCM_FLOAT
            val bytes = ByteBuffer.allocate(samples.size * if (floats) 4 else 2).order(ByteOrder.nativeOrder())
            for (sample in samples) {
                if (floats) bytes.putFloat(sample) else bytes.putShort((sample * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            bytes.flip()
            add(bytes)
        }
    }

    private companion object {
        /** How long the sound before and after a change overlap. */
        const val BLEND_MS = 8

        /** How far the sound after a change may be moved to fit. */
        const val SHIFT_MS = 10

        /** The periods that are looked for in the sound: 50 to 400 Hz; shorter ones repeat within these. */
        const val SHORTEST_PERIOD_MS = 2
        const val LONGEST_PERIOD_MS = 20
        const val PAST_MS = LONGEST_PERIOD_MS + BLEND_MS + 2

        /** The lowest pitch that Sonic looks for; it holds back two periods of it. */
        const val LOWEST_HZ = 65

        /** Below this there is nothing to compare. */
        const val SILENCE = 1e-7f

        /** How much better the farthest place must fit than none. */
        const val FAR_MALUS = 0.05f
    }
}

/**
 * The player's audio steps: [first], then the skipping of silence, then [SpeedStep]. [beforeChange] runs
 * on the playback thread when speed and pitch are about to be set.
 */
@OptIn(UnstableApi::class)
class SpeedChain(
    first: Array<AudioProcessor>,
    private val silence: SilenceSkippingAudioProcessor,
    private val beforeChange: Runnable,
) : AudioProcessorChain {
    private val speed = SpeedStep()
    private val processors: Array<AudioProcessor> = arrayOf(*first, silence, speed)

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        beforeChange.run()
        speed.set(playbackParameters)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
        silence.setEnabled(skipSilenceEnabled)
        return skipSilenceEnabled
    }

    override fun getMediaDuration(playoutDuration: Long): Long = speed.mediaDuration(playoutDuration)

    override fun getSkippedOutputFrameCount(): Long = silence.skippedFrames
}
