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
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player's updates while a request, such as one for a token, keeps the coordinator busy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectQueuedUpdatesTest {
    private val rig = ConnectTestRig()

    @After
    fun close() = rig.close()

    /** Runs [updates] while the coordinator is busy and returns how many entries they left in its queue. */
    private fun queuedBy(updates: () -> Unit): Int {
        val answered = CountDownLatch(1)
        val asked = CountDownLatch(1)
        rig.executor.execute {
            asked.countDown()
            answered.await()
        }
        asked.await()
        val before = rig.executor.queue.size
        updates()
        val queued = rig.executor.queue.size - before
        answered.countDown()
        rig.drain()
        return queued
    }

    @Test
    fun onlyTheNewestStateOfASongWaits() {
        rig.start()
        rig.snapshot(rig.playing(positionMs = 10_000L))
        assertTrue(rig.await { rig.puts.lastOrNull()?.trackUri?.endsWith(rig.oldTrack) == true })
        val queued = queuedBy {
            repeat(180) { rig.coordinator.onPlaybackSnapshot(rig.playing(positionMs = 11_000L + it * 1_000L)) }
        }
        assertEquals(1, queued)
    }

    @Test
    fun aPauseAnotherSongAndASeekArrive() {
        rig.start()
        rig.snapshot(rig.playing(positionMs = 10_000L))
        val queued = queuedBy {
            repeat(20) { rig.coordinator.onPlaybackSnapshot(rig.playing(positionMs = 11_000L + it * 1_000L)) }
            repeat(20) { rig.coordinator.onPlaybackSnapshot(rig.paused(positionMs = 30_000L)) }
            repeat(20) { rig.coordinator.onPlaybackSnapshot(rig.playing(rig.desktopTrack, positionMs = 50_000L + it * 1_000L)) }
            rig.coordinator.onPositionDiscontinuity(5_000L, 180_000L)
            repeat(20) { rig.coordinator.onPlaybackSnapshot(rig.playing(rig.desktopTrack, positionMs = 6_000L + it * 1_000L)) }
        }
        assertEquals("playing, paused, the other song, its seek and what followed", 5, queued)
        assertTrue(rig.await { rig.puts.last().let { it.active && it.trackUri?.endsWith(rig.desktopTrack) == true } })
    }
}
