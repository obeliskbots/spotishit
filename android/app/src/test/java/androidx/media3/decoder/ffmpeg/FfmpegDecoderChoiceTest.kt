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

import android.app.Application
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.music.spotui.audio.AudioOffloadPolicy
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.audio.OutputDelay
import com.music.spotui.di.PlaybackRenderers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioSystem

/** Checks that a song is decoded in the app whenever neither the audio chip nor a hardware decoder plays it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FfmpegDecoderChoiceTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val mp3 = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_MPEG)
        .setSampleRate(44_100)
        .setChannelCount(2)
        .build()

    private fun decoder(name: String, hardware: Boolean, mime: String = MimeTypes.AUDIO_MPEG) =
        MediaCodecInfo.newInstance(name, mime, mime, null, hardware, !hardware, hardware, false, false)

    private fun opensHardware(vararg decoders: MediaCodecInfo) =
        FfmpegAudioRenderer.opensHardwareDecoder(app, decoders.toList(), mp3)

    @Test
    fun aHardwareDecoderBehindTheSoftwareOneIsNeverOpened() {
        val software = decoder("c2.android.mp3.decoder", hardware = false)
        val vendor = decoder("OMX.VENDOR.AUDIO.DECODER.MP3", hardware = true)
        assertFalse(opensHardware(software, vendor))
        assertTrue(opensHardware(vendor, software))
        assertTrue(opensHardware(decoder("c2.android.flac.decoder", hardware = false, MimeTypes.AUDIO_FLAC), vendor))
        assertFalse(opensHardware())
    }

    @Test
    fun aSongTheChipMayNotPlayIsDecodedInTheApp() {
        ShadowAudioSystem.setDirectPlaybackSupport(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_MP3)
                .setSampleRate(44_100)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
            AudioAttributes.DEFAULT.platformAudioAttributes,
            AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED,
        )
        val selector = DefaultTrackSelector(app)
        val filter = CrossfadeFilterAudioProcessor { false }
        val renderer = PlaybackRenderers(app, selector, filter, BeatVisualizerAudioProcessor(1f), OutputDelay())
            .createRenderers(
                Handler(Looper.getMainLooper()),
                object : VideoRendererEventListener {},
                object : AudioRendererEventListener {},
                TextOutput { },
                MetadataOutput { },
            )
            .filterIsInstance<FfmpegAudioRenderer>()
            .single()
        fun allowOffload(allowed: Boolean) {
            selector.parameters = selector.parameters.buildUpon()
                .setAudioOffloadPreferences(AudioOffloadPolicy.buildPreferences(allowed))
                .build()
        }
        allowOffload(true)
        assertFalse(renderer.decodesInProcess(mp3))
        allowOffload(false)
        assertTrue(renderer.decodesInProcess(mp3))
        allowOffload(true)
        assertFalse(renderer.decodesInProcess(mp3))
    }
}
