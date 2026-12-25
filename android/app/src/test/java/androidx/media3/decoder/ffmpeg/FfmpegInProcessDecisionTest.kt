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
package androidx.media3.decoder.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.BooleanSupplier

/** Checks which formats the FFmpeg renderer takes from the platform renderer. */
class FfmpegInProcessDecisionTest {
    private var queries = 0
    private fun answer(value: Boolean) = BooleanSupplier { queries++; value }

    private fun format(mime: String?, codecs: String? = null, rate: Int = 44_100, header: Boolean = true, encrypted: Boolean = false) =
        Format.Builder()
            .setSampleMimeType(mime)
            .setCodecs(codecs)
            .setSampleRate(rate)
            .setChannelCount(2)
            .setInitializationData(if (header) listOf(ByteArray(2)) else emptyList())
            .setCryptoType(if (encrypted) C.CRYPTO_TYPE_FRAMEWORK else C.CRYPTO_TYPE_NONE)
            .build()

    private fun aac(codecs: String? = "mp4a.40.2", rate: Int = 44_100, container: String? = MimeTypes.AUDIO_MP4) =
        format(MimeTypes.AUDIO_AAC, codecs, rate).buildUpon().setContainerMimeType(container).build()

    private fun suits(format: Format) = FfmpegAudioRenderer.suitsInProcess(format)

    private fun decide(suitable: Boolean, offload: Boolean = false, hardware: Boolean = false) =
        FfmpegAudioRenderer.decodesInProcess(suitable, answer(offload), answer(hardware))

    @Test
    fun formatsThatSoundTheSameSuitTheRenderer() {
        assertTrue(suits(format(MimeTypes.AUDIO_FLAC)))
        assertTrue(suits(format(MimeTypes.AUDIO_ALAC)))
        assertTrue(suits(format(MimeTypes.AUDIO_MPEG)))
        assertTrue(suits(format(MimeTypes.AUDIO_OPUS, rate = 48_000)))
        assertTrue(suits(format(MimeTypes.AUDIO_VORBIS)))
    }

    @Test
    fun theAacOfSongsSuitsTheRenderer() {
        assertTrue(suits(aac()))
        assertTrue(suits(aac(rate = 48_000)))
        assertTrue(suits(aac(container = MimeTypes.VIDEO_MP4)))
        assertTrue(suits(aac().buildUpon().setChannelCount(1).build()))
    }

    @Test
    fun otherAacStaysWithThePlatform() {
        for (codecs in listOf("mp4a.40.5", "mp4a.40.29", "mp4a.40.42", null)) assertFalse(suits(aac(codecs)))
        for (container in listOf(MimeTypes.VIDEO_MP2T, MimeTypes.AUDIO_AAC, null)) assertFalse(suits(aac(container = container)))
        assertFalse(suits(aac(rate = 24_000)))
        assertFalse(suits(aac(rate = 96_000)))
        assertFalse(suits(aac().buildUpon().setChannelCount(6).build()))
        assertFalse(suits(aac().buildUpon().setInitializationData(emptyList()).build()))
        assertFalse(suits(aac().buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()))
    }

    @Test
    fun otherFormatsMissingHeadersAndEncryptionStayWithThePlatform() {
        assertFalse(suits(format(MimeTypes.AUDIO_MPEG_L2)))
        assertFalse(suits(format(null)))
        assertFalse(suits(format(MimeTypes.AUDIO_OPUS, header = false)))
        assertFalse(suits(format(MimeTypes.AUDIO_FLAC, encrypted = true)))
    }

    @Test
    fun theDecoderDelayOfMp3MovesTheTrimValues() {
        val file = format(MimeTypes.AUDIO_RAW).buildUpon().setEncoderDelay(576).setEncoderPadding(1_681).build()
        val trimmed = Mp3DelaySink.withoutDecoderDelay(file)
        assertEquals(576 + 529, trimmed.encoderDelay)
        assertEquals(1_681 - 529, trimmed.encoderPadding)
        assertEquals(0, Mp3DelaySink.withoutDecoderDelay(format(MimeTypes.AUDIO_RAW)).encoderPadding)
    }

    @Test
    fun offloadAndHardwareDecodersKeepThePlatformRenderer() {
        assertTrue(decide(suitable = true))
        assertFalse(decide(suitable = true, offload = true))
        assertFalse(decide(suitable = true, hardware = true))
    }

    @Test
    fun thePlatformIsNotAskedAboutFormatsThatDoNotSuit() {
        assertFalse(decide(suitable = false))
        assertEquals(0, queries)
    }
}
