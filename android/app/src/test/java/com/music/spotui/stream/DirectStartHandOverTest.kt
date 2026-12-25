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

package com.music.spotui.stream

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.preference.PreferenceManager
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.RestorePoint
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import java.time.Duration
import kotlinx.coroutines.Job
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
 * Checks the start position that the next route receives when a Direct attempt stops, and the
 * position a retry after a connection loss starts from.
 *
 * A Direct attempt that played a song and then failed hands the position it reached to the
 * route that takes over (a stream extension), so that route does not start at the beginning.
 * An attempt that fails before it played keeps the listener's latest seek. A retry samples only
 * a player that holds the failed song, never one that still holds the previous song. The
 * delayed web seek after a hand-over applies only while the web player plays the song and no
 * newer position intent arrived.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectStartHandOverTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    @Suppress("DEPRECATION")
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val songA = "spotify:track:handover-a"
    private val songB = "spotify:track:handover-b"
    // Far above the app's request counter, so a new request can never receive the same token.
    private val token = 7_000_000_000L
    private val players = ArrayList<ExoPlayer>()

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        installApplication()
        SongPlayer.appCtx = context
        reset()
    }

    @After
    fun tearDown() {
        reset()
        players.forEach { it.release() }
        players.clear()
        SongPlayer.appCtx = null
    }

    /**
     * H5: Direct plays A for 90 s and fails while playing; the start watch had already ended the
     * held target. The next route (a stream extension, which takes the position when it
     * prepares) starts at 90 s.
     */
    @Test
    fun failureAfterNinetySecondsHandsThePositionToTheNextRoute() {
        select(songA)
        val attempt = attempt(songA)
        attempt.player = player(90_000L, playing = true)
        attempt.started = true
        attempt.played = true
        assertFalse(SongPlayer.startPending())

        attempt.fail("test network failure")

        // The attempt asked for the song again (a new request of the same song).
        assertEquals(songA, SongPlayer.currentRequest)
        assertTrue(songPlayerField("currentRequestToken").getLong(null) != token)
        assertEquals(90_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * H5: the same failure while the listener has paused waits for Play. A seek made meanwhile
     * is the newer intent, and Play hands that position, not the one Direct reached, to the next
     * route.
     */
    @Test
    fun failureWhilePausedKeepsTheReachedPositionAndANewerSeekWins() {
        select(songA)
        val attempt = attempt(songA)
        attempt.player = player(90_000L, playing = false)
        attempt.started = true
        attempt.played = true

        attempt.fail("test network failure")

        assertTrue(ProtectedSpotify.unfinished())
        assertTrue(SongPlayer.startPending())
        assertEquals(90_000L, restorePoint().startTarget(songA))

        assertTrue(SongPlayer.seekTo(120_000L))
        assertEquals(120_000L, restorePoint().startTarget(songA))

        // Play carries the deferred failure out and hands the song to the next route.
        assertTrue(ProtectedSpotify.playPending())
        assertEquals(120_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * H5: an attempt that fails before it prepared a player keeps the listener's seek (42 s) as
     * the start position, even though its own target is still 0 because it did not know the
     * song's length yet.
     */
    @Test
    fun failureBeforePreparationKeepsTheHeldSeek() {
        select(songA)
        val attempt = attempt(songA)
        attempt.resumeAt = 0L
        assertTrue(ProtectedSpotify.unfinished())
        assertTrue(SongPlayer.startPending())
        restorePoint().holdStart(songA, 42_000L)

        attempt.fail("test preparation failure")

        assertEquals(42_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * H5: an attempt that fails before it prepared, with no held target, hands over its own
     * target (the restore point it took).
     */
    @Test
    fun failureBeforePreparationHandsOverTheAttemptsOwnTarget() {
        select(songA)
        val attempt = attempt(songA)
        attempt.resumeAt = 64_000L

        attempt.fail("test preparation failure")

        assertEquals(64_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * H6: A is paused at 140 s in the player. B is selected and the listener seeks to 42 s while
     * a Direct attempt for B resolves without a player. A connection loss now retries B from
     * 42 s, not from A's 140 s.
     */
    @Test
    fun retryAfterAConnectionLossNeverSamplesThePreviousSong() {
        val exo = player(140_000L, playing = false)
        playerField().set(null, exo)
        identities()[exo] = SongPlayer.NativePlaybackIdentity(1L, songA, null)
        select(songB)
        songPlayerField("awaitingStart").setBoolean(null, true)
        attempt(songB)
        assertTrue(ProtectedSpotify.owns())

        restorePoint().holdStart(songB, 42_000L)
        assertEquals(42_000L, SongPlayer.retryPositionFor(songB))

        // A new song with no position intent retries from the beginning.
        restorePoint().clearStart(songB)
        assertEquals(0L, SongPlayer.retryPositionFor(songB))
    }

    /**
     * H6: the retry position becomes B's held target while the connection is down; a seek made
     * during the wait replaces it, and the retry starts there.
     */
    @Test
    fun seekDuringTheConnectionWaitIsWhereTheRetryStarts() {
        val exo = player(140_000L, playing = false)
        playerField().set(null, exo)
        identities()[exo] = SongPlayer.NativePlaybackIdentity(1L, songA, null)
        select(songB)
        restorePoint().holdStart(songB, 42_000L)

        beginNetworkRecovery(songB, SongPlayer.retryPositionFor(songB))
        assertEquals(42_000L, restorePoint().startTarget(songB))

        assertTrue(SongPlayer.seekTo(60_000L))
        assertEquals(60_000L, SongPlayer.takeRestorePositionFor(songB))
    }

    /** H6: a connection loss right after B was selected retries B at its beginning. */
    @Test
    fun connectionLossWithoutAPositionRetriesAtTheBeginning() {
        val exo = player(140_000L, playing = false)
        playerField().set(null, exo)
        identities()[exo] = SongPlayer.NativePlaybackIdentity(1L, songA, null)
        select(songB)

        beginNetworkRecovery(songB, SongPlayer.retryPositionFor(songB))

        assertTrue(restorePoint().hasStartTarget(songB))
        assertEquals(0L, SongPlayer.takeRestorePositionFor(songB))
    }

    /**
     * M16: the delayed web seek after a hand-over applies only while the web player plays the
     * song and no newer position intent (a seek, a restore point) has arrived.
     */
    @Test
    fun delayedWebSeekNeedsWebOwnershipAndAnUnchangedIntent() {
        select(songA)
        val revision = SongPlayer.startIntentRevision()
        // A native route (a stream extension) took over: the web player does not own playback.
        assertFalse(SongPlayer.webMayApplyHandOver(songA, revision))

        webOwns(true)
        assertTrue(SongPlayer.webMayApplyHandOver(songA, revision))
        assertFalse(SongPlayer.webMayApplyHandOver(songB, revision))

        // The listener seeks within the 1.5 s before the delayed seek runs.
        assertTrue(SongPlayer.seekTo(20_000L))
        assertFalse(SongPlayer.webMayApplyHandOver(songA, revision))
    }

    /**
     * M17: the listener paused while Direct still looks up the song's length (no route is
     * starting it any more), then seeks to 42 s. The seek stays the start target that Direct
     * applies once it can prepare.
     */
    @Test
    fun seekWhilePausedDuringTheLengthLookupStaysTheStartTarget() {
        select(songA)
        val attempt = attempt(songA)
        attempt.wantPlay = false
        assertFalse(SongPlayer.awaitingStart)
        assertTrue(SongPlayer.startPending())

        assertTrue(SongPlayer.seekTo(42_000L))

        assertEquals(42_000L, restorePoint().startTarget(songA))
    }

    /**
     * M14: A took a start target of 92 s and was paused before it played. A new explicit start
     * of the same song (a tap) begins at 0; the old target is not carried over.
     */
    @Test
    fun explicitNewStartOfTheSameSongDropsTheOldTarget() {
        select(songA)
        restorePoint().holdStart(songA, 92_000L)

        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(songA, context)

        assertEquals(0L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * M26: the same start from a screen that does not mark its origin (an album, a playlist, a
     * media browser pick) also begins at 0.
     */
    @Test
    fun unmarkedNewStartOfTheSameSongDropsTheOldTarget() {
        select(songA)
        restorePoint().holdStart(songA, 92_000L)

        SongPlayer.playSong(songA, context)

        assertEquals(0L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * M26: a restart that continues the request (a replay after an account change, a start once
     * the connection is back) keeps its start target.
     */
    @Test
    fun continuingTheSameRequestKeepsItsTarget() {
        select(songA)
        restorePoint().holdStart(songA, 92_000L)

        SongPlayer.continueCurrentRequest()
        SongPlayer.playSong(songA, context)

        assertEquals(92_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * Astra review M38: A was restored at 90 s and no route has taken that stored point. The
     * listener picks A again from a list (a new start, not a resume): it begins at 0.
     */
    @Test
    fun listenerPickOfARestoredSongDropsItsUntakenStoredPoint() {
        SongPlayer.setRestorePoint(songA, 90_000L)

        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(songA, context)

        assertEquals(0L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * Astra review M38: a resume keeps the stored point, a handover names its own position even
     * for a start the listener chose, and a continuation applies only to the request it was
     * marked for.
     */
    @Test
    fun resumeAndHandoverKeepTheirPositionAndAContinuationStaysWithItsRequest() {
        SongPlayer.setRestorePoint(songA, 90_000L)
        SongPlayer.markNextPlayOrigin("resume")
        SongPlayer.playSong(songA, context)
        assertEquals(90_000L, SongPlayer.takeRestorePositionFor(songA))

        SongPlayer.handOverStart(songB, 50_000L)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(songB, context)
        assertEquals(50_000L, SongPlayer.takeRestorePositionFor(songB))

        SongPlayer.continueCurrentRequest()
        SongPlayer.setRestorePoint(songA, 30_000L)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(songA, context)
        assertEquals(0L, SongPlayer.takeRestorePositionFor(songA))
    }

    /** M14: Play on the same paused song resumes it and keeps its start target. */
    @Test
    fun resumingTheSameSongKeepsItsTarget() {
        select(songA)
        restorePoint().holdStart(songA, 92_000L)

        SongPlayer.markNextPlayOrigin("resume")
        SongPlayer.playSong(songA, context)

        assertEquals(92_000L, SongPlayer.takeRestorePositionFor(songA))
    }

    /**
     * H10: A was restored at 42 s, and its Direct attempt reached its first frame paused (it
     * counts as played, but no audio started, so the held 42 s target was not ended). A seek to
     * 10 s now replaces that target: a failure before the seek completes hands 10 s to the next
     * route, and a rebuilt player applies 10 s.
     */
    @Test
    fun seekAfterAPausedFirstFrameReplacesTheOlderStartTarget() {
        select(songA)
        restorePoint().holdStart(songA, 42_000L)
        val attempt = attempt(songA)
        attempt.player = player(42_000L, playing = false)
        playerField().set(null, attempt.player)
        attempt.started = true
        attempt.played = true
        attempt.wantPlay = false
        assertFalse(SongPlayer.startPending())

        assertTrue(SongPlayer.seekTo(10_000L))

        assertEquals(10_000L, restorePoint().startTarget(songA))
        assertEquals(10_000L, SongPlayer.handOverDirectStart(songA, 10_000L, false))
    }

    /**
     * M27: Direct played A to 40 s, the listener seeks to 1:30 and the attempt rebuilds its
     * source for the seek. A connection loss before the seek completes retries at 1:30, not at
     * the beginning.
     */
    @Test
    fun connectionLossDuringAMidTrackDirectSeekRetriesAtTheSeek() {
        select(songA)
        val attempt = attempt(songA)
        attempt.player = player(40_000L, playing = true)
        playerField().set(null, attempt.player)
        attempt.started = true
        attempt.played = true

        assertTrue(SongPlayer.seekTo(90_000L))
        // The attempt prepares the seek position again before it plays on.
        attempt.started = false

        assertFalse(restorePoint().hasStartTarget(songA))
        assertEquals(90_000L, ProtectedSpotify.reachedPosition(songA))
        assertEquals(90_000L, SongPlayer.retryPositionFor(songA))
    }

    /**
     * M23: A (140 s into it) is loaded in the player. B, 1:20 long, is selected and its start
     * was paused before any route loaded it. B's catalog length and start position are reported,
     * never A's. Once a route (a Direct attempt, which registers no identity) loads B into the
     * same player, the player's own values are reported again.
     */
    @Test
    fun lengthAndPositionOfTheEarlierSongAreNotReportedForTheNewOne() {
        val exo = player(0L, playing = false)
        exo.setMediaItem(MediaItem.fromUri("file:///handover-a.mp3"))
        exo.seekTo(140_000L)
        playerField().set(null, exo)
        identities()[exo] = SongPlayer.NativePlaybackIdentity(1L, songA, null)
        SongPlayer.registerQueue(listOf(song(songB, 79_783)))

        SongPlayer.playSong(songB, context)
        assertTrue(songPlayerField("previousSongItem").get(null) === exo.currentMediaItem)
        // The start was paused before a route loaded B.
        songPlayerField("awaitingStart").setBoolean(null, false)
        SongPlayer.currentRequest = songB

        assertTrue(SongPlayer.showsPreviousSong())
        assertEquals(79_783L, SongPlayer.getDuration())
        assertEquals(0L, SongPlayer.getCurrentPosition())
        restorePoint().holdStart(songB, 42_000L)
        assertEquals(42_000L, SongPlayer.getCurrentPosition())

        exo.setMediaItem(MediaItem.fromUri("file:///handover-b.mp3"))
        assertFalse(SongPlayer.showsPreviousSong())
        assertEquals(exo.currentPosition, SongPlayer.getCurrentPosition())
    }

    /**
     * Astra review M37: A (140 s into it) is loaded and B is started, then paused during its
     * lookup, before any route loads it. A seek becomes B's start target and Play waits for B's
     * start; neither moves or resumes A.
     */
    @Test
    fun pauseSeekAndPlayDuringTheLookupStayWithTheNewSong() {
        val exo = player(0L, playing = false)
        exo.setMediaItem(MediaItem.fromUri("file:///handover-a.mp3"))
        exo.seekTo(140_000L)
        playerField().set(null, exo)
        identities()[exo] = SongPlayer.NativePlaybackIdentity(1L, songA, null)
        SongPlayer.registerQueue(listOf(song(songB, 79_783)))

        SongPlayer.playSong(songB, context)
        SongPlayer.pause()
        assertFalse(songPlayerField("awaitingStart").getBoolean(null))

        assertTrue(SongPlayer.seekTo(30_000L))
        assertEquals(140_000L, exo.currentPosition)
        assertEquals(30_000L, restorePoint().startTarget(songB))
        assertEquals(30_000L, SongPlayer.getCurrentPosition())

        SongPlayer.play()
        assertFalse(exo.playWhenReady)
        assertEquals(songB, SongPlayer.currentRequest)
    }

    private fun song(query: String, durationMs: Int) = SongsModel(
        id = query.hashCode(), title = "Song", album = "Album", singer = "Artist", coverUri = "",
        url = query, durationMs = durationMs,
    )

    /**
     * Astra review M62: native A is still loaded, paused and without an identity, when the web
     * player takes over the current request C. A seek, during C's start or after its audio
     * began, goes to the web player and replaces the start position it still holds for C. It
     * does not move A or become a held target nobody applies.
     */
    @Test
    fun seekAfterTheWebPlayerTookTheRequestGoesToItNotToTheOutgoingItem() {
        val songC = "spotify:track:handover-c"
        SongPlayer.registerSongs(
            listOf(SongsModel(id = 3, title = "C", album = "", singer = "", coverUri = "", url = songC, durationMs = 200_000)),
        )
        val outgoing = MediaItem.fromUri("file:///handover-a")
        val a = ExoPlayer.Builder(context).build().apply {
            setMediaItem(outgoing)
            seekTo(30_000L)
            players += this
        }
        playerField().set(null, a)
        songPlayerField("previousSongItem").set(null, outgoing)
        select(songC)
        webOwns(true)
        webField("lastRequestedKind").set(null, "track")
        webField("lastRequestedTrack").set(null, "handover-c")
        webField("pendingResumePositionMs").set(null, 90_000L)
        webField("pendingResumeSeekArmed").set(null, true)
        try {
            assertFalse(SongPlayer.startPending())

            assertTrue(SongPlayer.seekTo(42_000L))

            assertEquals(30_000L, a.currentPosition)
            assertEquals(0L, restorePoint().startTarget(songC))
            assertFalse("the web player's older start position is replaced", webField("pendingResumeSeekArmed").get(null) as Boolean)
        } finally {
            webField("lastRequestedKind").set(null, null)
            webField("lastRequestedTrack").set(null, null)
            webField("pendingResumePositionMs").set(null, 0L)
            webField("pendingResumeSeekArmed").set(null, false)
            webField("pendingCommand").set(null, null)
            val registry = songPlayerField("songByQuery").get(null)
            registry.javaClass.getMethod("remove", String::class.java).invoke(registry, songC)
        }
    }

    private fun webField(name: String) =
        SpotifyWebPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun attempt(query: String): ProtectedSpotify.Attempt {
        val attempt = ProtectedSpotify.Attempt(context, query, null, query.substringAfterLast(':'), 200_000L, token)
        activeField().set(null, attempt)
        return attempt
    }

    private fun select(query: String) {
        SongPlayer.currentRequest = query
        songPlayerField("currentRequestToken").setLong(null, token)
    }

    private fun player(positionMs: Long, playing: Boolean): ExoPlayer =
        ExoPlayer.Builder(context).build().apply {
            seekTo(positionMs)
            playWhenReady = playing
            players += this
        }

    private fun beginNetworkRecovery(query: String, positionMs: Long) {
        SongPlayer::class.java.getDeclaredMethod(
            "beginNetworkRecovery",
            Context::class.java, String::class.java, Long::class.javaPrimitiveType, Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(SongPlayer, context, query, token, positionMs)
    }

    private fun reset() {
        (songPlayerField("networkRecoveryJob").get(null) as Job?)?.cancel()
        songPlayerField("networkRecoveryJob").set(null, null)
        // Runs what a failed attempt posted (the delayed web seek checks its own request).
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        songPlayerField("networkRecoveryActive").setBoolean(null, false)
        songPlayerField("holdingFailedTrack").setBoolean(null, false)
        songPlayerField("awaitingStart").setBoolean(null, false)
        SongPlayer.currentRequest = ""
        activeField().set(null, null)
        restorePoint().clearStart()
        restorePoint().query = null
        restorePoint().positionMs = 0L
        ProtectedSpotify::class.java.getDeclaredField("skipOnce").apply { isAccessible = true }.set(null, null)
        identities().clear()
        playerField().set(null, null)
        songPlayerField("previousSongItem").set(null, null)
        songPlayerField("keepStartTargetFor").set(null, null)
        // A test of the end of a list leaves its first song cued.
        songPlayerField("listEndCue").set(null, null)
        webOwns(false)
        prefs.edit().remove(RestorePoint.QUERY_KEY).remove(RestorePoint.POSITION_KEY).commit()
    }

    private fun webOwns(value: Boolean) {
        SpotifyWebPlayer::class.java.getDeclaredField("ownsPlaybackState").apply { isAccessible = true }
            .setBoolean(null, value)
    }

    /** Restore preferences and the playback paths fall back to [MyApplication.instance]. */
    private fun installApplication() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    private fun activeField() = ProtectedSpotify::class.java.getDeclaredField("active").apply { isAccessible = true }
    private fun songPlayerField(name: String) =
        SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun playerField() = songPlayerField("player")
    private fun restorePoint() = songPlayerField("restorePoint").get(null) as RestorePoint

    @Suppress("UNCHECKED_CAST")
    private fun identities() =
        songPlayerField("nativeIdentityByPlayer").get(null) as MutableMap<ExoPlayer, SongPlayer.NativePlaybackIdentity>
}
