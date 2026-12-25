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

package com.music.spotui.di

import android.content.Context
import android.os.Handler
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioOffloadSupportProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.BitPerfect
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.audio.OffloadCheck
import com.music.spotui.audio.OutputDelay
import com.music.spotui.stream.PlaybackFfmpeg
import com.music.spotui.stream.ProtectedCodec
import com.music.spotui.stream.SoundFx
import java.util.ArrayList

/** Compressed audio queued in an offloaded audio track; see [PlaybackRenderers.buildAudioSink]. */
private const val OFFLOAD_BUFFER_DURATION_US = 15_000_000

/** Offload buffer length, in playing time, when the stream reports its bitrate. */
private const val OFFLOAD_BUFFER_PLAYING_US = 8_000_000L

/**
 * Sizes offloaded audio tracks by the stream's own bitrate.
 *
 * Media3 sizes an offload buffer from the codec's highest possible bitrate, so a 15 s
 * setting holds 40 s or more of a typical 256 kbit/s AAC stream. The renderer lets the
 * playback thread sleep only while that buffer is full, and the player keeps 15 s of
 * streamed audio (10 s for local files) ahead of the playback position, so a buffer larger
 * than that could not stay full and the thread stayed awake for long stretches of every
 * song. With a known bitrate the buffer holds [OFFLOAD_BUFFER_PLAYING_US] of audio, which
 * the player can always keep full. Other output modes, and streams with no bitrate, use
 * the Media3 sizing.
 */
private class OffloadBufferSizeProvider : DefaultAudioTrackBufferSizeProvider(
    DefaultAudioTrackBufferSizeProvider.Builder()
        .setOffloadBufferDurationUs(OFFLOAD_BUFFER_DURATION_US),
) {
    override fun get1xBufferSizeInBytes(
        minBufferSizeInBytes: Int,
        encoding: Int,
        outputMode: Int,
        pcmFrameSize: Int,
        sampleRate: Int,
        bitrate: Int,
    ): Int {
        val standard = super.get1xBufferSizeInBytes(
            minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate, bitrate,
        )
        if (outputMode != DefaultAudioSink.OUTPUT_MODE_OFFLOAD || bitrate <= 0) return standard
        val sized = OFFLOAD_BUFFER_PLAYING_US * bitrate / 8L / 1_000_000L
        if (sized <= 0L) return standard
        return minOf(standard.toLong(), sized).toInt()
    }
}

/**
 * The renderers of a playback player: Android's decoders, the FFmpeg decoder for what they cannot
 * read, and the audio output with the transition filter, the visualizer and the sound settings.
 * [trackSelector] is the player's; it knows whether the player may use hardware offload at the
 * moment ([PlayerOffload]).
 */
internal class PlaybackRenderers(
    context: Context,
    private val trackSelector: TrackSelector,
    private val filter: CrossfadeFilterAudioProcessor,
    private val visualizer: BeatVisualizerAudioProcessor,
    private val delay: OutputDelay,
) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        outAudioChannelCount: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableAudioTrackPlaybackParams: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(
            context,
            outAudioChannelCount,
            mediaCodecSelector,
            enableAudioTrackPlaybackParams,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        PlaybackFfmpeg.add(out, eventHandler, eventListener, audioSink)
        out.filterIsInstance<FfmpegAudioRenderer>().forEach { renderer ->
            renderer.setOffloadAllowed {
                trackSelector.parameters.audioOffloadPreferences.audioOffloadMode != AUDIO_OFFLOAD_MODE_DISABLED
            }
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatAudio: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val outputs = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider(DefaultAudioOffloadSupportProvider(context))
            // Media3 queues up to 50 s of compressed audio in an offloaded track. Once a song
            // has been written to the end, the playback thread checks every 10 ms until the
            // track has played out, so that final stretch kept a core busy for up to 50 s per
            // song. A shorter buffer still lets the processor sleep for seconds between
            // refills; see OffloadBufferSizeProvider.
            .setAudioTrackBufferSizeProvider(OffloadBufferSizeProvider())
            .build()
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatAudio)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioOutputProvider(OffloadCheck.watch(context, outputs))
            .setAudioProcessorChain(SoundFx.chain(filter, visualizer))
            .build()
        // Bit-perfect USB output asks for a matching mixer before each output plays, while it
        // is on; otherwise the wrapper only passes every call on.
        return BitPerfect.wrap(context, sink, delay)
    }

    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        return ProtectedCodec.adapterFactory(super.getCodecAdapterFactory()) as MediaCodecAdapter.Factory
    }
}
