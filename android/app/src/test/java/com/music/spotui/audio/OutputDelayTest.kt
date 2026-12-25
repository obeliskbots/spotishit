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
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A downloaded song on a phone with little memory, whose sound is heard some time after it was written. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutputDelayTest {
    private val delay = OutputDelay()
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).build()

    /** The silent time and the number of times the file is read on in five minutes of a song. */
    private data class Played(val silentMs: Long, val reads: Int)

    /** Plays a file through an output of which the last [lateMs] have left the phone's own buffer of 250 ms. */
    private fun play(control: LoadControl, lateMs: Long): Played {
        val player = PlayerId("test")
        val timeline = SinglePeriodTimeline(300_000_000L, true, false, false, null, MediaItem.fromUri("file:///song.flac"))
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        control.onPrepared(player)
        delay.configured(pcm)
        var loaded = 0L
        var written = 0L
        // What the device has taken, which is heard [lateMs] later.
        var taken = 0L
        var silent = 0L
        var reads = 0
        var reading = false
        for (now in 0L until 300_000L step STEP_MS) {
            val heard = (taken - lateMs).coerceAtLeast(0L)
            delay.written(written * 1_000L)
            delay.heard(heard * 1_000L)
            val goOn = control.shouldContinueLoading(
                LoadControl.Parameters(player, timeline, period, heard * 1_000L, (loaded - heard) * 1_000L, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET),
            )
            if (goOn && !reading) reads++
            // A file is read far faster than it plays, from the step after the decision on.
            if (reading) loaded += STEP_MS * 20
            reading = goOn
            written = minOf(loaded, taken + 250L)
            if (written - taken >= STEP_MS) taken += STEP_MS else if (now > 1_000L) silent += STEP_MS
        }
        return Played(silent, reads)
    }

    @Test
    fun aLateOutputDoesNotRunDry() {
        for (late in listOf(900L, 1_250L, 2_200L, 4_000L)) {
            assertEquals("$late ms late", 0L, play(SmallLoadControl(delay), late).silentMs)
        }
    }

    @Test
    fun theFileIsReadAsOftenAsBefore() {
        val before = DefaultLoadControl.Builder().setBufferDurationsMsForLocalPlayback(1_000, 5_000, 250, 500)
            .setBufferDurationsMsForStreaming(15_000, 50_000, 250, 1_500).setTargetBufferBytes(4_194_304).build()
        val usual = play(before, 100L)
        assertEquals("a usual output", usual, play(SmallLoadControl(delay), 100L))
        assertEquals("a late one", usual.reads, play(SmallLoadControl(delay), 2_200L).reads)
    }

    @Test
    fun onlySoundThatWasWrittenAndHeardIsMeasured() {
        delay.configured(pcm)
        delay.written(3_000_000L)
        delay.heard(1_000_000L)
        assertEquals(2_000_000L, delay.us)
        delay.flushed()
        delay.heard(9_000_000L)
        assertEquals("nothing was written since the jump", 2_000_000L, delay.us)
        delay.configured(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        delay.written(12_000_000L)
        delay.heard(4_000_000L)
        assertEquals("a compressed output holds many seconds", 0L, delay.us)
    }

    private companion object {
        const val STEP_MS = 10L
    }
}
