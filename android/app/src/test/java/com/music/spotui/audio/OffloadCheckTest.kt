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

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OffloadCheckTest {
    private var position = 0
    private val reports = mutableListOf<Boolean>()
    private val start = OffloadStart(Handler(Looper.getMainLooper()), { position }, reports::add)

    private fun pass(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))

    @Test
    fun aMovingPositionIsReportedAsPlayingOnce() {
        start.begin()
        pass(1_000)
        position = 11_025
        pass(1_000)
        assertEquals(listOf(true), reports)
        pass(10_000)
        assertEquals(listOf(true), reports)
    }

    @Test
    fun aPositionThatStaysIsReportedAsSilent() {
        start.begin()
        pass(OffloadStart.LONGEST_MS - 1)
        assertTrue(reports.isEmpty())
        pass(1)
        assertEquals(listOf(false), reports)
    }

    /** The new output starts with the position where the one before it ended, and then goes back. */
    @Test
    fun thePositionOfTheOutputBeforeDoesNotCountAsPlaying() {
        position = 900_000
        start.begin()
        pass(1_500)
        position = 0
        pass(3_000)
        assertEquals(listOf(false), reports)
    }

    @Test
    fun aSlowChipThatStartsAfterThePositionWentBackIsPlaying() {
        position = 900_000
        start.begin()
        pass(1_500)
        position = 0
        pass(1_000)
        position = 11_025
        pass(1_000)
        assertEquals(listOf(true), reports)
    }

    @Test
    fun aPausedOutputIsNotReported() {
        start.begin()
        pass(3_500)
        start.cancel()
        pass(10_000)
        assertTrue(reports.isEmpty())
    }

    private val store = RuntimeEnvironment.getApplication().getSharedPreferences("offload_test", Context.MODE_PRIVATE)

    @Test
    fun aChipThatNeverPlayedIsNotUsedAgain() {
        val record = OffloadRecord(store, "system 1")
        assertTrue(record.trusted)
        record.stayedSilent()
        assertFalse(record.trusted)
        assertFalse(OffloadRecord(store, "system 1").trusted)
    }

    @Test
    fun aChipThatHasPlayedMayFailOnceInARow() {
        val record = OffloadRecord(store, "system 1")
        record.played()
        record.stayedSilent()
        assertTrue(record.trusted)
        record.played()
        record.stayedSilent()
        assertTrue(record.trusted)
        record.stayedSilent()
        assertFalse(record.trusted)
    }

    @Test
    fun aSystemUpdateTriesTheChipAgain() {
        OffloadRecord(store, "system 1").stayedSilent()
        assertTrue(OffloadRecord(store, "system 2").trusted)
    }
}
