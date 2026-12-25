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
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * How far the sound that was written to the audio output of one player is ahead of the sound that is
 * heard. That is what the output holds and what the device needs to play it, from a few hundred
 * milliseconds to some seconds. [BitPerfect.Sink] reports both on the playback thread, which also reads [us].
 */
internal class OutputDelay {
    /** The delay measured last, in microseconds of the song. */
    var us = 0L
        private set
    private var measured = false
    private var writtenUs = C.TIME_UNSET

    /** An output that takes compressed sound holds many seconds of it, which says nothing about the device. */
    fun configured(format: Format) {
        measured = format.sampleMimeType == MimeTypes.AUDIO_RAW
        if (!measured) us = 0L
    }

    fun written(presentationTimeUs: Long) {
        writtenUs = presentationTimeUs
    }

    fun heard(positionUs: Long) {
        if (!measured || writtenUs == C.TIME_UNSET || positionUs == AudioSink.CURRENT_POSITION_NOT_SET) return
        us = (writtenUs - positionUs).coerceAtLeast(0L)
    }

    fun flushed() {
        writtenUs = C.TIME_UNSET
    }
}

/**
 * How much music a phone with little memory keeps loaded: 1 to 5 s of a local file and 15 to 50 s of a
 * stream. The player counts from the sound that is heard, so an output that is far behind would have been
 * given everything before 1 s is left, and would fall silent until the file is read again. What is written
 * more than [USUAL_US] ahead is therefore left out of the count. The window keeps its length, so the file
 * is not read more often.
 */
@UnstableApi
internal class SmallLoadControl(private val delay: OutputDelay) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    /* minBufferMs = */ 15_000,
    /* minBufferForLocalPlaybackMs = */ 1_000,
    /* maxBufferMs = */ 50_000,
    /* maxBufferForLocalPlaybackMs = */ 5_000,
    /* bufferForPlaybackMs = */ 250,
    /* bufferForPlaybackForLocalPlaybackMs = */ 250,
    /* bufferForPlaybackAfterRebufferMs = */ 1_500,
    /* bufferForPlaybackAfterRebufferForLocalPlaybackMs = */ 500,
    /* targetBufferBytes = */ 4_194_304,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS_FOR_LOCAL_PLAYBACK,
    DEFAULT_BACK_BUFFER_DURATION_MS,
    DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val written = delay.us - USUAL_US
        if (written <= 0L) return super.shouldContinueLoading(parameters)
        return super.shouldContinueLoading(with(parameters) {
            LoadControl.Parameters(
                playerId, timeline, mediaPeriodId, playbackPositionUs, (bufferedDurationUs - written).coerceAtLeast(0L),
                playbackSpeed, playWhenReady, rebuffering, targetLiveOffsetUs, lastRebufferRealtimeMs,
            )
        })
    }

    private companion object {
        /** A delay up to this leaves half a second to read on. */
        const val USUAL_US = 500_000L
    }
}
