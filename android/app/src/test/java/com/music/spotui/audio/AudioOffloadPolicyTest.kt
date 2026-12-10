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
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOffloadPolicyTest {

    @Test
    fun enablesOffloadOnlyWhenNoPcmConsumerIsActive() {
        assertTrue(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = false,
                speedOrPitchChanged = false,
                crossfadeActive = false,
                djAudioEnabled = false,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = true,
                soundFxActive = false,
                speedOrPitchChanged = false,
                crossfadeActive = false,
                djAudioEnabled = false,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = true,
                speedOrPitchChanged = false,
                crossfadeActive = false,
                djAudioEnabled = false,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = false,
                speedOrPitchChanged = true,
                crossfadeActive = false,
                djAudioEnabled = false,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = false,
                speedOrPitchChanged = false,
                crossfadeActive = true,
                djAudioEnabled = false,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = false,
                speedOrPitchChanged = false,
                crossfadeActive = false,
                djAudioEnabled = true,
                liveVisualizerActive = false,
            ),
        )
        assertFalse(
            AudioOffloadPolicy.shouldEnableOffload(
                directOwned = false,
                soundFxActive = false,
                speedOrPitchChanged = false,
                crossfadeActive = false,
                djAudioEnabled = false,
                liveVisualizerActive = true,
            ),
        )
    }

    @Test
    fun buildsExpectedOffloadPreferences() {
        val enabled = AudioOffloadPolicy.buildPreferences(true)
        assertEquals(
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED,
            enabled.audioOffloadMode,
        )
        assertFalse(enabled.isGaplessSupportRequired)
        assertFalse(enabled.isSpeedChangeSupportRequired)

        val disabled = AudioOffloadPolicy.buildPreferences(false)
        assertEquals(
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            disabled.audioOffloadMode,
        )
    }

    @Test
    fun wakeModeMatchesPlayerActivityAndSourceLocality() {
        assertEquals(C.WAKE_MODE_NONE, AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = false, isLocalSource = false))
        assertEquals(C.WAKE_MODE_NONE, AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = false, isLocalSource = true))
        assertEquals(C.WAKE_MODE_LOCAL, AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = true, isLocalSource = true))
        assertEquals(C.WAKE_MODE_NETWORK, AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = true, isLocalSource = false))
    }

    @Test
    fun crossfadeFilterBypassesPipelineWhenDisabled() {
        val processor = CrossfadeFilterAudioProcessor(canActivate = { false })
        val pcm16 = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        val configured = processor.configure(pcm16)
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, configured)
        assertFalse(processor.isActive)

        val activeProcessor = CrossfadeFilterAudioProcessor(canActivate = { true })
        val configuredActive = activeProcessor.configure(pcm16)
        assertEquals(pcm16, configuredActive)
        assertTrue(activeProcessor.isActive)
    }
}
