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

package com.music.spotui.ui.components

import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * When the pictures of a playing Canvas are shown. A display frame costs the phone about the same
 * however little changes in it, so a decoration over the video is drawn in the frames that show a
 * new picture anyway. A player reports here once this is its
 * [androidx.media3.exoplayer.ExoPlayer.setVideoFrameMetadataListener].
 */
@OptIn(UnstableApi::class)
object VideoPictures : VideoFrameMetadataListener {
    /** When the frame of the app begins that the display shows together with the latest picture, in nanoseconds. */
    @Volatile
    private var frameAt = 0L

    /** The same moment by the times in the video alone, which do not fall on frames of the display. */
    @Volatile
    private var dueAt = 0L

    /** The time from one picture to the next, in nanoseconds. */
    @Volatile
    private var every = 0L
    private var lastUs = 0L

    /** Called on the player's thread, up to 50 milliseconds before the picture is due. */
    override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        val step = (presentationTimeUs - lastUs) * 1_000L
        lastUs = presentationTimeUs
        if (step in SHORTEST..LONGEST) every = step
        val period = DisplayFrames.period
        val lead = DisplayFrames.lead
        // The player releases a picture 0.8 of a frame before a frame begins; the display shows it as soon as it can.
        val frame = releaseTimeNs + (period * 8 / 10 + lead) % period - lead
        val due = dueAt + every
        dueAt = if (abs(due - frame) > period) frame else due.coerceIn(frame - period / 2, frame + period / 2)
        frameAt = frame
    }

    /** Whether a picture was reported a moment ago. */
    fun playing(): Boolean = every > 0L && System.nanoTime() - frameAt < LONGEST

    /** While a video plays, rests until the time to draw what is shown together with its next picture. */
    suspend fun awaitNext() {
        if (!playing()) return
        val now = System.nanoTime()
        rest((next(now) - DisplayFrames.period / 2 - now) / 1_000_000L)
    }

    /** When the frame of the app begins that is shown with the first picture to come after [now]. */
    internal fun next(now: Long): Long {
        val period = DisplayFrames.period
        val latest = frameAt
        var frame = latest
        var due = dueAt
        while (frame - period / 10 < now) {
            due += every
            frame = latest + ((due - latest) / period.toDouble()).roundToLong() * period
        }
        return frame
    }

    private const val SHORTEST = 8_000_000L
    private const val LONGEST = 100_000_000L
}
