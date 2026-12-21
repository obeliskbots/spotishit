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

package com.music.spotui.connect

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.queue.QueueTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks when the Connect sample loop samples each second and when it uses the steady interval,
 * and the choice of the selected song that the samples report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectSampleIntervalTest {

    private val steady = ConnectManager.STEADY_SAMPLE_INTERVAL_MS

    private fun interval(
        changedRecently: Boolean = false,
        castPlaying: Boolean = false,
        speed: Float = 1f,
        pageHolds: Boolean = false,
        nearEnd: Boolean = false,
    ) = ConnectManager.sampleInterval(changedRecently, castPlaying, speed, pageHolds, nearEnd)

    @Test
    fun aSongPlayingOnWithoutChangesIsSampledAtTheSteadyInterval() {
        assertEquals(steady, interval())
    }

    @Test
    fun everyReasonForSecondSamplesKeepsTheOneSecondRate() {
        assertEquals(1_000L, interval(changedRecently = true))
        assertEquals(1_000L, interval(castPlaying = true))
        assertEquals(1_000L, interval(speed = 1.5f))
        assertEquals(1_000L, interval(pageHolds = true))
        assertEquals(1_000L, interval(nearEnd = true))
    }

    @Test
    fun theEndWindowStartsInTimeForTheRestartChecks() {
        val duration = 180_000L
        // Sampled 20 s before the end, one steady interval ago: still outside the window.
        assertFalse(ConnectManager.nearTrackEnd(duration - 20_000L, duration, 0L, steady, 1f))
        // Sampled 13 s before the end, one steady interval ago: 8 s are left, inside the window.
        assertTrue(ConnectManager.nearTrackEnd(duration - 13_000L, duration, 0L, steady, 1f))
        // The window is longer than one steady interval, so a sample in the last four seconds
        // (what the coordinator's restart check needs) always comes from the one-second rate.
        assertTrue(ConnectManager.END_WINDOW_MS - steady >= 3_500L)
    }

    @Test
    fun anUnknownDurationNeverCountsAsNearTheEnd() {
        assertFalse(ConnectManager.nearTrackEnd(10_000L, 0L, 0L, 60_000L, 1f))
    }

    @Test
    fun theSelectedSongIsChosenLikeThePlaybackQueue() {
        val a = song(1)
        val b = song(2)
        val c = song(3)
        val queue = listOf(a, b, c)
        assertSame("the entry at the index with the selected id", b, QueueTools.selectedSong(queue, 1, 2))
        assertSame("the entry with the selected id when the index is stale", c, QueueTools.selectedSong(queue, 0, 3))
        assertSame("the entry at the index when no entry has the id", a, QueueTools.selectedSong(queue, 0, 9))
        assertNull(QueueTools.selectedSong(emptyList(), 0, 1))
    }

    private fun song(i: Int): SongsModel {
        val id = "%022d".format(i)
        return SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:$id", id)
    }
}
