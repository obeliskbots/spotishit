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

package com.music.spotui.podcast

import android.app.Application
import android.os.Looper
import com.music.spotui.di.SongPlayer
import com.music.spotui.replay.PlaybackObserver
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks that an episode wakes the main thread while it plays and not while it is paused. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PausedEpisodeTest {

    private val context = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private var asked = true

    private fun advance(ms: Long) = main.idleFor(Duration.ofMillis(ms))

    @After
    fun tearDown() {
        SongPlayer.currentRequest = ""
        advance(6_000)
        PlaybackObserver.resetForTest()
        PlaybackObserver.askedToPlay = { false }
    }

    @Test
    fun aPausedEpisodePlansNothing() {
        PlaybackObserver.resetForTest()
        PlaybackObserver.audible = { false }
        PlaybackObserver.askedToPlay = { asked }
        SponsorSkip.setEnabled(context, false)
        SongPlayer.currentRequest = "episode:4rOoJ6Egrf8K2IrywzwOMk"

        PodcastProgress.track(context)
        SponsorSkip.track(context)
        advance(10_000)
        assertNotEquals("a playing episode is watched", Duration.ZERO, main.nextScheduledTaskTime)

        asked = false
        advance(10_000)
        assertEquals("nothing is planned while it is paused", Duration.ZERO, main.nextScheduledTaskTime)

        asked = true
        SponsorSkip.playbackChanged()
        advance(10_000)
        assertNotEquals("it is watched again", Duration.ZERO, main.nextScheduledTaskTime)
    }
}
