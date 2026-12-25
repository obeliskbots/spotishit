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
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Test

class BitPerfectSinkTest {
    private val requested = ArrayList<Int>()
    private var encoding = C.ENCODING_PCM_16BIT
    private val mixers = object : BitPerfect.Mixers {
        override fun encodingFor(format: Format) = encoding
        override fun request(format: Format) {
            requested += format.sampleRate
        }
    }

    /** Whether the output takes a buffer completely. */
    private var takesBuffers = true

    /** The encodings the player's output was configured with. */
    private val opened = ArrayList<Int>()
    private val output = java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(AudioSink::class.java),
    ) { _, method, _ ->
        if (method.name == "configure") opened += BitPerfect.outputEncodingForThisThread()
        if (method.name == "handleBuffer") takesBuffers else null
    } as AudioSink

    private fun sink() = BitPerfect.Sink(output, mixers)

    private fun pcm(rate: Int): Format =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelCount(2).build()

    @Test
    fun aPreparedSongLeavesTheMixerToTheOneThatPlays() {
        val current = sink()
        current.play()
        current.configure(pcm(44_100), 0, null)
        val next = sink()
        next.configure(pcm(48_000), 0, null)
        assertEquals(listOf(44_100), requested)

        current.pause()
        next.play()
        assertEquals(listOf(44_100, 48_000), requested)
    }

    @Test
    fun aSongThatFollowsInTheSamePlayerAsksAtOnce() {
        val sink = sink()
        sink.play()
        sink.configure(pcm(44_100), 0, null)
        sink.configure(pcm(96_000), 0, null)
        assertEquals(listOf(44_100, 96_000), requested)
    }

    @Test
    fun theSongThatPlaysIsMatchedWhenTheSwitchIsTurnedOn() {
        val current = sink()
        current.configure(pcm(44_100), 0, null)
        current.play()
        val next = sink()
        next.configure(pcm(48_000), 0, null)
        requested.clear()
        opened.clear()
        current.write()
        assertEquals("nothing changed", emptyList<Int>(), requested)

        encoding = C.ENCODING_PCM_24BIT
        BitPerfect.applyToPlayingSong()
        takesBuffers = false
        next.write()
        assertEquals("the prepared song waits", emptyList<Int>(), requested)
        current.write()
        current.write()
        assertEquals("once", listOf(44_100), requested)
        assertEquals(listOf(C.ENCODING_PCM_24BIT), opened)
    }

    @Test
    fun aHalfTakenBufferIsFinishedBeforeTheOutputChanges() {
        val sink = sink()
        sink.configure(pcm(44_100), 0, null)
        sink.play()
        requested.clear()
        takesBuffers = false
        sink.write()
        BitPerfect.applyToPlayingSong()
        takesBuffers = true
        sink.write()
        assertEquals(emptyList<Int>(), requested)
        sink.write()
        assertEquals(listOf(44_100), requested)
    }

    private fun AudioSink.write() = handleBuffer(java.nio.ByteBuffer.allocate(4), 0L, 1)

    @Test
    fun aDacConnectedWhilePausedGetsItsSampleFormatOnPlay() {
        val sink = sink()
        sink.play()
        sink.configure(pcm(44_100), 0, null)
        sink.pause()
        encoding = C.ENCODING_PCM_24BIT
        sink.play()
        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT), opened)
        assertEquals(listOf(44_100, 44_100), requested)
    }
}
