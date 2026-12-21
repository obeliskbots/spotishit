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

    private fun decide(mime: String?, encrypted: Boolean = false, offload: Boolean = false, hardware: Boolean = false) =
        FfmpegAudioRenderer.decodesInProcess(mime, encrypted, answer(offload), answer(hardware))

    @Test
    fun losslessFormatsWithoutOffloadOrHardwareDecoderAreDecodedInProcess() {
        assertTrue(decide(MimeTypes.AUDIO_FLAC))
        assertTrue(decide(MimeTypes.AUDIO_ALAC))
    }

    @Test
    fun offloadHardwareDecodersAndEncryptionKeepThePlatformRenderer() {
        assertFalse(decide(MimeTypes.AUDIO_FLAC, offload = true))
        assertFalse(decide(MimeTypes.AUDIO_FLAC, hardware = true))
        assertFalse(decide(MimeTypes.AUDIO_FLAC, encrypted = true))
    }

    @Test
    fun otherFormatsAreNotTakenAndThePlatformIsNotAsked() {
        for (mime in listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS, null)) {
            assertFalse(decide(mime))
        }
        assertFalse(decide(MimeTypes.AUDIO_FLAC, encrypted = true))
        assertEquals(0, queries)
    }
}
