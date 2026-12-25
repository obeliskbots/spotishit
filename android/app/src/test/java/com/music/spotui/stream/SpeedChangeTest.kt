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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.google.common.collect.ImmutableList
import com.music.spotui.karaoke.Karaoke
import com.music.spotui.karaoke.KaraokeStage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Changes speed and pitch while a tone plays through the player's own chain of audio steps, in the order
 * in which the player's output does it: what the steps hold is played out, the new speed is set and the
 * steps are flushed. Nothing of the song may be lost, played twice or interrupted by it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeedChangeTest {
    private val rate = 48_000
    private val savedConfig = SoundFx.config
    private val savedFx = SoundFx.fx
    private val savedLevel = Karaoke.level

    @After
    fun restore() {
        SoundFx.config = savedConfig
        SoundFx.fx = savedFx
        ReflectionHelpers.setField(Karaoke, "session", null)
        Karaoke.setLevel(savedLevel)
    }

    /** Karaoke with its simple reduction on [processor], as after a tap on it. */
    private fun sing(processor: Any) {
        val type = Class.forName(Karaoke::class.java.name + "\$Session")
        val session = type.declaredConstructors.minBy { it.parameterCount }.apply { isAccessible = true }
            .newInstance(ReflectionHelpers.createNullProxy(ExoPlayer::class.java), "song", processor, KaraokeStage(null), null, 0L)
        ReflectionHelpers.setField(session, "simple", true)
        ReflectionHelpers.setField(Karaoke, "session", session)
        Karaoke.setLevel(0f)
    }

    /** The left channel of [seconds] of a tone of 220 Hz. Each of [changes] sets speed and pitch after so many seconds. */
    private fun play(seconds: Double, changes: List<Pair<Double, PlaybackParameters>>, karaoke: Boolean = false): FloatArray {
        val chain = SoundFx.chain(idle(), idle())
        if (karaoke) sing(chain.audioProcessors.first { it is SoundProcessor })
        val steps = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
        steps.configure(AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        chain.applyPlaybackParameters(PlaybackParameters.DEFAULT)
        steps.flush()
        val heard = ArrayList<Float>()
        fun take() {
            while (true) {
                val out = steps.output
                if (!out.hasRemaining()) return
                out.order(ByteOrder.nativeOrder())
                while (out.hasRemaining()) {
                    heard += out.short / 32768f
                    out.short
                }
            }
        }
        val waiting = ArrayDeque(changes)
        val blocks = (seconds * 100).toInt()
        var n = 0
        repeat(blocks) { block ->
            while (waiting.isNotEmpty() && block >= waiting.first().first * 100) {
                steps.queueEndOfStream()
                while (!steps.isEnded) take()
                chain.applyPlaybackParameters(waiting.removeFirst().second)
                steps.flush()
            }
            val buffer = ByteBuffer.allocateDirect(rate / 100 * 4).order(ByteOrder.nativeOrder())
            repeat(rate / 100) {
                val sample = (8000 * sin(2 * PI * 220 * n++ / rate)).toInt().toShort()
                buffer.putShort(sample).putShort(sample)
            }
            buffer.flip()
            while (buffer.hasRemaining()) {
                steps.queueInput(buffer)
                take()
            }
        }
        steps.queueEndOfStream()
        while (!steps.isEnded) take()
        return heard.toFloatArray()
    }

    private fun idle() = TeeAudioProcessor(object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = Unit
        override fun handleBuffer(buffer: ByteBuffer) = Unit
    })

    private fun FloatArray.level(from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += this[i] * this[i]
        return sqrt(sum / (to - from))
    }

    /** The largest bend between neighbouring samples from [from] to [to]; a click is many times that of the tone. */
    private fun FloatArray.bend(from: Int, to: Int) = (from until to).maxOf { abs(this[it] - 2 * this[it - 1] + this[it - 2]) }

    private fun effects() = mapOf(
        "nothing" to {
            SoundFx.config = SoundConfig(false, FloatArray(EqualizerPresets.BANDS.size), 0f, 0f, false, 0f, 0, -14f)
            SoundFx.fx = SoundEffect.OFF
        },
        "equalizer" to {
            SoundFx.config = SoundConfig(true, FloatArray(EqualizerPresets.BANDS.size) { 3f }, 0f, EqualizerPresets.PRESET_BASS_DB, false, 0f, 0, -14f)
            SoundFx.fx = SoundEffect.OFF
        },
        "reverb" to {
            SoundFx.config = SoundConfig(false, FloatArray(EqualizerPresets.BANDS.size), 0f, 0f, false, 0f, 0, -14f)
            SoundFx.fx = SoundEffect(SoundScenes.VALUES[SoundScenes.indexOf("Slowed + reverb")])
        },
    )

    /** What is wrong in [heard] around [at], where the sound changed: a click, or a moment that is quieter or louder. */
    private fun faults(what: String, heard: FloatArray, at: Int): List<String> = buildList {
        val before = heard.bend(at - rate / 5, at - rate / 10)
        val after = heard.bend(at - rate / 20, at + rate / 10)
        if (after > 4 * before + 0.002f) add("$what: a click, $after instead of $before")
        val steady = heard.level(at - rate / 5, at - rate / 10)
        val levels = (at - rate / 20..at + rate / 10 step 48).map { heard.level(it, it + rate / 100) / steady }
        if (levels.min() < 0.8 || levels.max() > 1.2) add("$what: the level goes from ${levels.min()} to ${levels.max()}")
    }

    @Test
    fun aChangeIsHeardWithoutAGapOrAClick() {
        val changes = listOf(
            PlaybackParameters(1f, 1f) to PlaybackParameters(1.2f, 1f), PlaybackParameters(1f, 1f) to PlaybackParameters(1f, 1.1f),
            PlaybackParameters(1.2f, 1f) to PlaybackParameters(1.25f, 1f), PlaybackParameters(1.1f, 1f) to PlaybackParameters(1f, 1f),
            PlaybackParameters(0.8f, 0.8f) to PlaybackParameters(0.85f, 0.85f), PlaybackParameters(1f, 0.9f) to PlaybackParameters(1f, 0.95f),
        )
        val faults = ArrayList<String>()
        for ((name, set) in effects()) for ((from, to) in changes) for (time in listOf(1.0, 1.03)) {
            set()
            val heard = play(1.5, listOf(0.0 to from, time to to))
            val at = (time * rate / from.speed).toInt()
            val what = "$name, ${from.speed}/${from.pitch} to ${to.speed}/${to.pitch} at $time"
            faults += faults(what, heard, at)
            // The two parts are moved by less than a period of the sound, so that they fit.
            assertEquals("$what: length", at + (1.5 - time) * rate / to.speed, heard.size.toDouble(), rate * 0.003)
        }
        assertEquals("", faults.joinToString("\n"))
    }

    /** The filters of karaoke began again with every change. */
    @Test
    fun aChangeIsNotHeardInKaraoke() {
        effects().getValue("nothing")()
        val faults = ArrayList<String>()
        for (time in listOf(1.0, 1.01, 1.03)) for (speed in listOf(1.05f, 0.9f)) {
            val heard = play(1.5, listOf(time to PlaybackParameters(speed, 1f)), karaoke = true)
            faults += faults("$speed at $time", heard, (time * rate).toInt())
        }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun aSliderThatIsMovedDoesNotInterruptTheSong() {
        val faults = ArrayList<String>()
        for ((name, set) in effects()) {
            set()
            val steps = (0 until 20).map { 1.0 + it * 0.05 to PlaybackParameters(1f + it * 0.02f, 1f) }
            val heard = play(2.5, steps)
            val wanted = rate + steps.sumOf { 0.05 * rate / it.second.speed } - 0.05 * rate / steps.last().second.speed +
                0.55 * rate / steps.last().second.speed
            assertEquals("$name: length", wanted, heard.size.toDouble(), rate * 0.011)
            var at = rate.toDouble()
            for ((_, parameters) in steps) {
                faults += faults("$name at ${parameters.speed}", heard, at.toInt())
                at += 0.05 * rate / parameters.speed
            }
        }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun theSongIsPlayedToItsEnd() {
        effects().getValue("nothing")()
        for (speed in listOf(0.7f, 1f, 1.3f)) {
            val heard = play(1.0, listOf(0.0 to PlaybackParameters(speed, 1f)))
            assertEquals("$speed", rate / speed.toDouble(), heard.size.toDouble(), 3.0)
            val end = heard.level(heard.size - rate / 100, heard.size)
            assertEquals("$speed: the last moment is as loud as the rest", heard.level(rate / 4, rate / 2), end, 0.01)
        }
    }

    /** Songs follow each other at a speed of 1.5, in mono, stereo and surround, with and without a change of the format. */
    @Test
    fun songsThatFollowEachOtherArePlayedToTheirEnd() {
        val kinds = listOf(1, 2, 6).flatMap { channels -> listOf(44_100, 96_000).map { AudioFormat(it, channels, C.ENCODING_PCM_16BIT) } }
        for ((name, set) in effects()) {
            set()
            for (first in kinds) for (second in setOf(first, AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))) for (after in listOf(1.5f, 1f)) {
                val what = "$name, $first to $second, 1.5 to $after"
                val chain = SoundFx.chain(idle(), idle())
                val steps = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
                for ((format, speed) in listOf(first to 1.5f, second to after)) {
                    chain.applyPlaybackParameters(PlaybackParameters(speed))
                    val made = steps.configure(format)
                    steps.flush()
                    assertEquals(what, format, made)
                    val heard = samples(steps, format, 0.5)
                    assertEquals("$what: length", 0.5 * format.sampleRate / speed, heard.size.toDouble() / format.channelCount, format.sampleRate * 0.011)
                    val end = heard.copyOfRange(heard.size - format.sampleRate / 50 * format.channelCount, heard.size)
                    assertTrue("$what: the end is heard, ${end.maxOf(::abs)}", end.maxOf(::abs) in 0.1f..0.95f)
                }
            }
        }
    }

    /** What comes out of [steps] for [seconds] of a tone in pieces of different lengths, up to its end. */
    private fun samples(steps: AudioProcessingPipeline, format: AudioFormat, seconds: Double): FloatArray {
        val heard = ArrayList<Float>()
        fun take() {
            while (true) {
                val out = steps.output
                if (!out.hasRemaining()) return
                out.order(ByteOrder.nativeOrder())
                while (out.hasRemaining()) heard += out.short / 32768f
            }
        }
        val all = (seconds * format.sampleRate).toInt()
        val lengths = java.util.Random(7)
        var n = 0
        while (n < all) {
            val count = minOf(1 + lengths.nextInt(3_000), all - n)
            val buffer = ByteBuffer.allocateDirect(count * format.bytesPerFrame).order(ByteOrder.nativeOrder())
            repeat(count) {
                val sample = (8000 * sin(2 * PI * 220 * n++ / format.sampleRate)).toInt().toShort()
                repeat(format.channelCount) { buffer.putShort(sample) }
            }
            buffer.flip()
            while (buffer.hasRemaining()) {
                steps.queueInput(buffer)
                take()
            }
        }
        steps.queueEndOfStream()
        while (!steps.isEnded) take()
        return heard.toFloatArray()
    }

    /** After a seek another part of the song follows, so the sound from before it must not ring on. */
    @Test
    fun aSeekStillEndsTheReverb() {
        effects().getValue("reverb")()
        val sound = SoundProcessor()
        sound.configure(AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        sound.flush()
        sound.queueInput(tone(rate))
        sound.output
        sound.flush()
        sound.queueInput(ByteBuffer.allocateDirect(rate * 4).order(ByteOrder.nativeOrder()))
        val out = sound.output.order(ByteOrder.nativeOrder())
        while (out.hasRemaining()) assertEquals(0, out.short.toInt())
    }

    private fun tone(frames: Int): ByteBuffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder()).apply {
        repeat(frames) { n -> (8000 * sin(2 * PI * 220 * n / rate)).toInt().toShort().let { putShort(it).putShort(it) } }
        flip()
    }
}
