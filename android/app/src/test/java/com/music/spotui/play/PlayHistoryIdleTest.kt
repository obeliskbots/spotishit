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
package com.music.spotui.play

import android.app.Application
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.forgetEarlierSong
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies that [PlayHistory] stops sampling the current entry while nothing plays and nothing
 * is asked to play, and samples again after [PlayHistory.playbackChanged].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayHistoryIdleTest {

    private var active = true

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before
    fun setUp() {
        // Earlier tests in the same sandbox may have left a sample planned on a looper that
        // Robolectric has since emptied.
        PlayHistory.resetForTest()
        forgetEarlierSong()
    }

    @After
    fun tearDown() {
        PlayHistory.active = java.util.function.BooleanSupplier { false }
        PlayHistory.started(null)
        PlayHistory.resetForTest()
    }

    @Test
    fun samplingStopsWhilePausedAndResumesOnAPlaybackChange() {
        PlayHistory.active = java.util.function.BooleanSupplier { active }
        val id = "0tSrQ0P2CeT5ueFUw4VeCS"
        PlayHistory.started(Song.of(SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:$id", id)))
        assertTrue(PlayHistory.sampling())
        advance(10_000)
        assertTrue("samples continue while playing", PlayHistory.sampling())

        // Paused: the next sample is the last one planned.
        active = false
        advance(4_000)
        assertFalse(PlayHistory.sampling())
        advance(10 * 60_000L)
        assertFalse("no sample runs while paused", PlayHistory.sampling())

        // Resumed: the playing state change plans samples again.
        active = true
        PlayHistory.playbackChanged()
        advance(100)
        assertTrue(PlayHistory.sampling())
        advance(10_000)
        assertTrue(PlayHistory.sampling())
    }

    /** The first song waits, paused, after the end of a list; hours later it counted as heard to its end. */
    @Test
    fun aSongThatOnlyWaitedIsNoPlay() {
        PlayHistory.active = java.util.function.BooleanSupplier { active }
        val waited = "0tSrQ0P2CeT5ueFUw4VeCS"
        val played = "1tSrQ0P2CeT5ueFUw4VeCS"
        active = false
        PlayHistory.started(Song.of(SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:$waited", waited, durationMs = 200_000)))
        advance(60 * 60_000L)
        active = true
        PlayHistory.started(Song.of(SongsModel(2, "Song", "Album", "Artist", "", "spotify:track:$played", played, durationMs = 200_000)))
        advance(30_000L)
        PlayHistory.started(null)
        assertEquals(listOf(played), PlayHistory.recent(10).map { it.sid })
    }
}
