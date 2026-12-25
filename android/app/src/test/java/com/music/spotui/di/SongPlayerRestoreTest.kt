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

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.preference.PreferenceManager
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Checks the restore and seek paths of [SongPlayer] that do not need a playing route: the
 * position watch runs once and never arms the restore point, repeat and a resumed parked
 * session end the start target, a seek made while a song starts becomes its start target, and
 * relative seeks use the starting song's target and length instead of the previous song's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongPlayerRestoreTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    @Suppress("DEPRECATION")
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private var exo: ExoPlayer? = null

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        field("appCtx").set(null, context)
        reset()
    }

    @After
    fun tearDown() {
        reset()
        exo?.release()
        exo = null
        field("appCtx").set(null, null)
    }

    /** H3 and M9: no five-second loop, and progress never becomes a one-time resume. */
    @Test
    fun positionWatchRunsOnceAndNeverArmsTheRestorePoint() {
        SongPlayer.currentRequest = "spotify:track:a"
        val start = SongPlayer::class.java.getDeclaredMethod("startPositionWatch").apply { isAccessible = true }
        start.invoke(SongPlayer)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))

        assertFalse(handler().hasCallbacks(watch()))
        assertEquals(0L, prefs.getLong(RestorePoint.POSITION_KEY, 0L))
        assertEquals("", prefs.getString(RestorePoint.QUERY_KEY, "") ?: "")
        // A repeat start of the same song therefore begins at 0.
        assertEquals(0L, restorePoint().take(prefs, "spotify:track:a", current = true))
    }

    /** M9: a watch posted before release does not run afterwards. */
    @Test
    fun stoppingTheWatchRemovesThePendingRun() {
        val start = SongPlayer::class.java.getDeclaredMethod("startPositionWatch").apply { isAccessible = true }
        val stop = SongPlayer::class.java.getDeclaredMethod("stopPositionWatch").apply { isAccessible = true }
        start.invoke(SongPlayer)
        assertTrue(handler().hasCallbacks(watch()))
        stop.invoke(SongPlayer)
        assertFalse(handler().hasCallbacks(watch()))
    }

    /** H3: repeat (the service's replay of the current song) ends a held target and a stored point. */
    @Test
    fun repeatStartsAtTheBeginning() {
        SongPlayer.setRestorePoint("spotify:track:a", 177_000L)
        assertEquals(177_000L, restorePoint().take(prefs, "spotify:track:a", current = true))
        SongPlayer.discardRestorePoint("spotify:track:a")
        assertEquals(0L, restorePoint().take(prefs, "spotify:track:a", current = true))
    }

    /** H4: a fallback route gets the target; a resumed parked session ends it once it plays. */
    @Test
    fun fallbackGetsTheTargetUntilARouteStarts() {
        SongPlayer.setRestorePoint("spotify:track:a", 92_000L)
        assertEquals(92_000L, restorePoint().take(prefs, "spotify:track:a", current = true))
        assertEquals(92_000L, restorePoint().take(prefs, "spotify:track:a", current = true))
        SongPlayer.restoreTargetUsed("spotify:track:a")
        assertEquals(0L, restorePoint().take(prefs, "spotify:track:a", current = true))
    }

    /** H4: a seek while the song starts (no player holds it yet) becomes its start target. */
    @Test
    fun seekWhileStartingBecomesTheStartTarget() {
        SongPlayer.setRestorePoint("spotify:track:b", 92_000L)
        SongPlayer.currentRequest = "spotify:track:b"
        setAwaiting(true)

        assertTrue(SongPlayer.seekTo(42_000L))
        assertEquals(42_000L, restorePoint().take(prefs, "spotify:track:b", current = true))
        // A seek to the beginning ends the target and the stored point.
        SongPlayer.setRestorePoint("spotify:track:b", 92_000L)
        assertTrue(SongPlayer.seekTo(0L))
        assertEquals(0L, restorePoint().take(prefs, "spotify:track:b", current = true))
    }

    /** M2: while B starts after a short A, Forward starts from B's target and is bounded by B. */
    @Test
    fun relativeSeekUsesTheStartingSong() {
        exo = ExoPlayer.Builder(context).build()
        field("player").set(null, exo)
        identities()[exo!!] = SongPlayer.NativePlaybackIdentity(1L, "spotify:track:a", null)
        SongPlayer.currentRequest = "spotify:track:b"
        setAwaiting(true)
        restorePoint().holdStart("spotify:track:b", 90_000L)

        // The wrapper still reports A: 12 s into a 30 s song.
        assertEquals(90_000L, SongPlayer.relativeSeekBase(12_000L))
        assertEquals(240_000L, SongPlayer.relativeSeekBound(30_000L, 240_000L))
        assertEquals(C.TIME_UNSET, SongPlayer.relativeSeekBound(30_000L, 0L))

        // Once the player holds B (for example while it rebuffers), B's own clock counts.
        identities()[exo!!] = SongPlayer.NativePlaybackIdentity(2L, "spotify:track:b", null)
        setAwaiting(false)
        assertEquals(95_000L, SongPlayer.relativeSeekBase(95_000L))
        assertEquals(240_000L, SongPlayer.relativeSeekBound(240_000L, 240_000L))
    }

    /** M15: before any route took it, B's stored point (90 s) is the base of a relative seek. */
    @Test
    fun relativeSeekUsesAStoredPointNoRouteTookYet() {
        SongPlayer.setRestorePoint("spotify:track:b", 90_000L)
        SongPlayer.currentRequest = "spotify:track:b"

        assertEquals(90_000L, SongPlayer.relativeSeekBase(0L))
    }

    /** A seek made while an episode is looked up is newer than the place stored for the episode. */
    @Test
    fun aSeekWhileAnEpisodeIsLookedUpIsKept() {
        val id = "4rOoJ6Egrf8K2IrywzwOMk"
        com.music.spotui.podcast.PodcastProgress.save(context, id, 600_000L, 3_000_000L)
        SongPlayer.currentRequest = "episode:$id"
        setAwaiting(true)

        SongPlayer.aimEpisodeCopy(context, "episode:$id", id, 3_000_000L)
        assertEquals(597_000L, restorePoint().take(prefs, "episode:$id", current = true))

        assertTrue(SongPlayer.seekTo(1_200_000L))
        SongPlayer.aimEpisodeCopy(context, "episode:$id", id, 3_000_000L)
        assertEquals(1_200_000L, restorePoint().take(prefs, "episode:$id", current = true))
    }

    private fun reset() {
        // The player is one object for all tests of the process; an earlier test may have left it starting.
        for (state in listOf("awaitingStart", "networkRecoveryActive", "holdingFailedTrack")) field(state).setBoolean(null, false)
        SongPlayer.currentRequest = ""
        restorePoint().clearStart()
        identities().clear()
        field("player").set(null, null)
        handler().removeCallbacks(watch())
    }

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun restorePoint() = field("restorePoint").get(null) as RestorePoint
    private fun handler() = field("positionHandler").get(null) as Handler
    private fun watch() = field("positionRunnable").get(null) as Runnable
    private fun setAwaiting(value: Boolean) = field("awaitingStart").setBoolean(null, value)

    @Suppress("UNCHECKED_CAST")
    private fun identities() =
        field("nativeIdentityByPlayer").get(null) as MutableMap<ExoPlayer, SongPlayer.NativePlaybackIdentity>
}
