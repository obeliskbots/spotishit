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

import android.media.AudioFormat
import com.music.spotui.audio.BitPerfect.MixerFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BitPerfectMixerTest {
    private val stereo = AudioFormat.CHANNEL_OUT_STEREO

    @Test
    fun sixteenBitIsPreferredWhenOffered() {
        val offered = listOf(
            MixerFormat(44_100, AudioFormat.ENCODING_PCM_32BIT, stereo),
            MixerFormat(44_100, AudioFormat.ENCODING_PCM_16BIT, stereo),
        )
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, BitPerfect.pickMixer(offered, 44_100, stereo)?.encoding)
    }

    @Test
    fun aDacWithOnlyWideModesStillGetsOne() {
        val offered = listOf(
            MixerFormat(48_000, AudioFormat.ENCODING_PCM_32BIT, stereo),
            MixerFormat(48_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, stereo),
            MixerFormat(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, stereo),
        )
        assertEquals(AudioFormat.ENCODING_PCM_24BIT_PACKED, BitPerfect.pickMixer(offered, 48_000, stereo)?.encoding)
        assertNull(BitPerfect.pickMixer(offered, 44_100, stereo))
        assertNull(BitPerfect.pickMixer(offered, 48_000, AudioFormat.CHANNEL_OUT_MONO))
    }

    @Test
    fun offeredModesAreSummarised() {
        val offered = listOf(
            MixerFormat(192_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, stereo),
            MixerFormat(44_100, AudioFormat.ENCODING_PCM_16BIT, stereo),
            MixerFormat(44_100, AudioFormat.ENCODING_PCM_24BIT_PACKED, stereo),
        )
        assertEquals("16/24-bit · 44.1–192 kHz", BitPerfect.describeModes(offered))
        assertEquals("", BitPerfect.describeModes(emptyList()))
    }
}
