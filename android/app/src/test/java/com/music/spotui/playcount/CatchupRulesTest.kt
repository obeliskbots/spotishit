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
package com.music.spotui.playcount

import com.music.spotui.playcount.CatchupRules.Decision
import com.music.spotui.playcount.CatchupRules.Outcome
import com.music.spotui.playcount.CatchupRules.Segment
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of Spotify Catchup, above all the ones that keep a play from being sent twice. */
class CatchupRulesTest {

    @Test
    fun whileNothingChangesTheLooksMoveApart() {
        assertEquals(listOf(1L, 1L, 1L, 2L, 4L, 8L, 8L), (1..7).map { CatchupRules.waitMs(it) / 60_000L })
    }

    // ---- recording a listen ---------------------------------------------------------------

    @Test
    fun ordinaryProgressExtendsOnePart() {
        var parts = emptyList<Segment>()
        var position = 0L
        repeat(60) {
            parts = CatchupRules.advance(parts, position, position + 1_000L, 1_000L, 1f)
            position += 1_000L
        }
        assertEquals(listOf(Segment(0L, 60_000L)), parts)
        assertEquals(60_000L, CatchupRules.listenedMs(parts))
    }

    @Test
    fun aSeekStartsANewPartAndAddsNoTime() {
        var parts = CatchupRules.advance(emptyList(), 0L, 20_000L, 20_000L, 1f)
        parts = CatchupRules.advance(parts, 20_000L, 90_000L, 1_000L, 1f)
        parts = CatchupRules.advance(parts, 90_000L, 100_000L, 10_000L, 1f)
        assertEquals(listOf(Segment(0L, 20_000L), Segment(90_000L, 100_000L)), parts)
        assertEquals(30_000L, CatchupRules.listenedMs(parts))
    }

    @Test
    fun aRestartFromTheBeginningIsANewPart() {
        var parts = CatchupRules.advance(emptyList(), 0L, 40_000L, 40_000L, 1f)
        parts = CatchupRules.advance(parts, 40_000L, 0L, 1_000L, 1f)
        parts = CatchupRules.advance(parts, 0L, 5_000L, 5_000L, 1f)
        assertEquals(listOf(Segment(0L, 40_000L), Segment(0L, 5_000L)), parts)
    }

    @Test
    fun fasterPlaybackIsNotTakenForASeek() {
        val parts = CatchupRules.advance(listOf(Segment(0L, 10_000L)), 10_000L, 12_000L, 1_000L, 2f)
        assertEquals(listOf(Segment(0L, 12_000L)), parts)
    }

    @Test
    fun manySeeksStayWithinTheLimit() {
        var parts = emptyList<Segment>()
        var position = 0L
        repeat(200) { index ->
            parts = CatchupRules.advance(parts, position, position + 1_000L, 1_000L, 1f)
            position += 1_000L
            // Jump ahead by a minute every step.
            parts = CatchupRules.advance(parts, position, position + 60_000L * (index % 3 + 1), 100L, 1f)
            position += 60_000L * (index % 3 + 1)
        }
        assertTrue(parts.size <= CatchupRules.MAX_SEGMENTS)
        assertEquals(200_000L, CatchupRules.listenedMs(parts))
    }

    // ---- deciding a finished listen ---------------------------------------------------------

    @Test
    fun aListenTheHiddenPageCountedIsNeverQueued() {
        assertEquals(Decision.COUNTED, CatchupRules.decide(listenedMs = 180_000L, pageMs = 25_000L, excluded = false))
        assertEquals(Decision.COUNTED, CatchupRules.decide(listenedMs = 180_000L, pageMs = CatchupRules.SAFE_COUNTED_MS, excluded = false))
    }

    @Test
    fun aShortListenThePageFollowedIsCounted() {
        // 15 s heard, of which the page played 11 s after its start-up time.
        assertEquals(Decision.COUNTED, CatchupRules.decide(listenedMs = 15_000L, pageMs = 11_000L, excluded = false))
    }

    @Test
    fun aListenUnderThirtySecondsThePageAlsoPlayedIsNotQueued() {
        // Spotify records no play for either; a replay could add a second history entry.
        assertEquals(Decision.COUNTED, CatchupRules.decide(listenedMs = 28_000L, pageMs = 4_000L, excluded = false))
        assertEquals(Decision.QUEUE, CatchupRules.decide(listenedMs = 28_000L, pageMs = 0L, excluded = false))
    }

    @Test
    fun thePagesStartUpTimeIsNotCountedAsMissed() {
        // 35 s heard: the closed page took 10 s to load and start, then played 18 s.
        assertEquals(Decision.COUNTED, CatchupRules.decide(listenedMs = 35_000L, pageMs = 18_000L, excluded = false, startingMs = 10_000L))
        assertEquals(Decision.QUEUE, CatchupRules.decide(listenedMs = 35_000L, pageMs = 18_000L, excluded = false))
        // A page that never played the song is not saved by its start-up time.
        assertEquals(Decision.QUEUE, CatchupRules.decide(listenedMs = 60_000L, pageMs = 0L, excluded = false, startingMs = 20_000L))
    }

    @Test
    fun anOfflineListenIsQueued() {
        assertEquals(Decision.QUEUE, CatchupRules.decide(listenedMs = 200_000L, pageMs = 0L, excluded = false))
        assertEquals(Decision.QUEUE, CatchupRules.decide(listenedMs = 200_000L, pageMs = 12_000L, excluded = false))
    }

    @Test
    fun excludedAndTooShortListensAreDropped() {
        assertEquals(Decision.EXCLUDED, CatchupRules.decide(listenedMs = 200_000L, pageMs = 0L, excluded = true))
        assertEquals(Decision.TOO_SHORT, CatchupRules.decide(listenedMs = 9_000L, pageMs = 0L, excluded = false))
    }

    // ---- a replay that stopped early --------------------------------------------------------

    @Test
    fun aReplayPastTheSafeMarkIsNeverSentAgain() {
        assertEquals(Outcome.SENT, CatchupRules.afterStop(targetMs = 200_000L, replayedMs = 21_000L, landed = true, attempts = 1))
        assertEquals(Outcome.SENT, CatchupRules.afterStop(targetMs = 200_000L, replayedMs = 21_000L, landed = true, attempts = 3))
    }

    @Test
    fun aShortListenPartlyReplayedIsSent() {
        assertEquals(Outcome.SENT, CatchupRules.afterStop(targetMs = 14_000L, replayedMs = 4_000L, landed = true, attempts = 1))
        assertEquals(Outcome.SENT, CatchupRules.afterStop(targetMs = 14_000L, replayedMs = 13_000L, landed = true, attempts = 1))
    }

    @Test
    fun aReplayThatNeverPlayedIsRetriedThenGivenUp() {
        assertEquals(Outcome.RETRY, CatchupRules.afterStop(targetMs = 200_000L, replayedMs = 0L, landed = false, attempts = 1))
        assertEquals(Outcome.RETRY, CatchupRules.afterStop(targetMs = 200_000L, replayedMs = 8_000L, landed = true, attempts = 2))
        assertEquals(Outcome.GIVE_UP, CatchupRules.afterStop(targetMs = 200_000L, replayedMs = 0L, landed = false, attempts = CatchupRules.MAX_ATTEMPTS))
    }

    // ---- continuing a listen after the process ended ----------------------------------------

    @Test
    fun theSameSongResumedSoonContinuesTheListen() {
        assertTrue(CatchupRules.continues("t1", 60_000L, 1_000_000L, "t1", 61_000L, 1_000_000L + 5 * 60_000L))
        assertTrue(CatchupRules.continues("t1", 60_000L, 1_000_000L, "t1", 56_000L, 1_000_000L))
        // A song that Spotify has recorded is saved only once: it played on for a minute after that.
        assertTrue(CatchupRules.continues("t1", 28_000L, 1_000_000L, "t1", 90_000L, 1_000_000L + 100_000L))
    }

    @Test
    fun anotherSongLaterOrElsewhereIsANewListen() {
        assertFalse(CatchupRules.continues("t1", 60_000L, 0L, "t2", 60_000L, 1_000L))
        assertFalse(CatchupRules.continues("t1", 60_000L, 0L, "t1", 60_000L, CatchupRules.RESUME_WINDOW_MS + 1L))
        assertFalse(CatchupRules.continues("t1", 60_000L, 0L, "t1", 0L, 1_000L))
        assertFalse(CatchupRules.continues("t1", 60_000L, 0L, "t1", 120_000L, 1_000L))
    }

    /** The time that passed is not known then. Two listens of one song would count it twice. */
    @Test
    fun aClockSetBackDoesNotSplitAListen() {
        assertTrue(CatchupRules.continues("t1", 60_000L, 10_000_000L, "t1", 60_000L, 5_000_000L))
        assertFalse("a song started again", CatchupRules.continues("t1", 60_000L, 10_000_000L, "t1", 0L, 5_000_000L))
    }

    // ---- keys and plans ---------------------------------------------------------------------

    @Test
    fun keysNameOneListen() {
        val a = CatchupRules.key("owner-hash-0123456789", "t1", 1_700_000_000_400L)
        assertEquals(a, CatchupRules.key("owner-hash-0123456789", "t1", 1_700_000_000_900L))
        assertNotEquals(a, CatchupRules.key("owner-hash-0123456789", "t1", 1_700_000_001_000L))
        assertNotEquals(a, CatchupRules.key("other-owner", "t1", 1_700_000_000_400L))
        assertNotEquals(a, CatchupRules.key("owner-hash-0123456789", "t2", 1_700_000_000_400L))
    }

    @Test
    fun planKeepsPartsInsideTheTrackAndJoinsOverlaps() {
        val plan = CatchupRules.plan(
            listOf(Segment(0L, 30_000L), Segment(29_500L, 60_000L), Segment(170_000L, 200_000L), Segment(10_000L, 10_400L)),
            durationMs = 180_000L,
        )
        assertEquals(listOf(Segment(0L, 60_000L), Segment(170_000L, 180_000L)), plan)
        assertEquals(70_000L, CatchupRules.listenedMs(plan))
    }

    // ---- when it may run ----------------------------------------------------------------------

    private val ready = CatchupRules.Conditions(
        enabled = true, countingOn = true, signedIn = true, online = true, steady = true,
        metered = false, mobileAllowed = false, dataSaver = false, batterySaver = false, batteryLow = false,
        listening = false, otherDevicePlaying = false, backedOff = false, manual = false,
        beforeBedtime = false, pageSupported = { true },
    )

    @Test
    fun theWebEngineIsAskedOnlyWhenNothingElseWaits() {
        assertEquals("This phone's WebView can't play Spotify", CatchupRules.blocker(ready.copy(pageSupported = { false })))
        val unasked = ready.copy(pageSupported = { error("the web engine was loaded") })
        assertEquals("Count plays on Spotify is off", CatchupRules.blocker(unasked.copy(countingOn = false)))
        assertEquals("Waiting while battery saver is on", CatchupRules.blocker(unasked.copy(batterySaver = true)))
    }

    @Test
    fun runsOnlyWhenEverythingAllows() {
        assertNull(CatchupRules.blocker(ready))
        assertEquals("Waiting while you listen", CatchupRules.blocker(ready.copy(listening = true)))
        assertEquals("Waiting for a connection", CatchupRules.blocker(ready.copy(online = false)))
        assertEquals("Waiting for Wi-Fi", CatchupRules.blocker(ready.copy(metered = true)))
        assertNull(CatchupRules.blocker(ready.copy(metered = true, mobileAllowed = true)))
        assertEquals("Waiting while Spotify plays on another device", CatchupRules.blocker(ready.copy(otherDevicePlaying = true)))
        assertEquals("Count plays on Spotify is off", CatchupRules.blocker(ready.copy(countingOn = false)))
    }

    @Test
    fun playsWaitForTheNightUnlessTheListenerSendsThem() {
        val day = ready.copy(beforeBedtime = true)
        assertEquals(CatchupRules.WAITS_FOR_BEDTIME, CatchupRules.blocker(day))
        assertNull(CatchupRules.blocker(day.copy(manual = true)))
    }

    @Test
    fun catchUpNowPassesOnlyTheSoftChecks() {
        val manual = ready.copy(manual = true)
        assertNull(CatchupRules.blocker(manual.copy(metered = true)))
        assertNull(CatchupRules.blocker(manual.copy(batterySaver = true)))
        assertNull(CatchupRules.blocker(manual.copy(backedOff = true)))
        assertEquals("Waiting while you listen", CatchupRules.blocker(manual.copy(listening = true)))
        assertEquals("Waiting for Wi-Fi (Data saver is on)", CatchupRules.blocker(manual.copy(dataSaver = true)))
        assertEquals("Waiting while Spotify plays on another device", CatchupRules.blocker(manual.copy(otherDevicePlaying = true)))
    }

    // ---- which skipped listens Catchup keeps --------------------------------------------------

    @Test
    fun onlyConnectionAndSpeedSkipsAreKept() {
        fun reason(speed: Float = 1f, online: Boolean = true, dataSaver: Boolean = false, enabled: Boolean = true) =
            PlayCountRules.skipReason(enabled, true, "t1", "Lossless", speed, online, dataSaver, true)
        assertTrue(PlayCountRules.catchable(reason(online = false)!!))
        assertTrue(PlayCountRules.catchable(reason(dataSaver = true)!!))
        assertTrue(PlayCountRules.catchable(reason(speed = 3f)!!))
        assertFalse(PlayCountRules.catchable(reason(enabled = false)!!))
        assertFalse(PlayCountRules.catchable(PlayCountRules.skipReason(true, true, "t1", "Spotify web", 1f, true, false, true)!!))
    }

    /** The page would go on to a song nobody played if the last one were left to end there. */
    @Test
    fun aSongHeardToItsEndStopsALittleBeforeIt() {
        assertEquals(178_500L, CatchupRules.stopAt(endMs = 180_000L, durationMs = 180_000L))
        assertEquals("a shorter version on Spotify", 173_500L, CatchupRules.stopAt(endMs = 180_000L, durationMs = 175_000L))
        assertEquals("left in the middle", 59_750L, CatchupRules.stopAt(endMs = 60_000L, durationMs = 180_000L))
        assertEquals("length not known", 59_750L, CatchupRules.stopAt(endMs = 60_000L, durationMs = 0L))
    }

    // ---- saved state ----------------------------------------------------------------------------

    @Test
    fun savedStateReadsBackTheSame() {
        val entry = CatchupStore.Entry(
            id = "e1", key = "k1", owner = "o1", trackId = "t1", title = "Song", artist = "Artist", cover = "https://i/1",
            startedAt = 1_700_000_000_000L, durationMs = 180_000L,
            segments = listOf(Segment(0L, 20_000L), Segment(90_000L, 100_000L)), reason = "Listened offline",
            attempts = 1, replaying = true, replayedMs = 4_000L, landed = true, triedAt = 1_700_000_100_000L,
        )
        val done = CatchupStore.Done("e0", "t0", "Old", "Artist", "", 60_000L, 60_000L, 1_700_000_050_000L, SpotifyCatchup.SENT)
        val state = CatchupStore.State(listOf(entry), listOf(done), listOf("k0", "k1"), sentCount = 3, sentMs = 400_000L, introduced = true)
        val text = CatchupStore.encode(state).toString()
        assertEquals(state, CatchupStore.decode(JSONObject(text)))

        val draft = CatchupStore.Draft(
            entry, lastPositionMs = 100_000L, pageMs = 3_000L, excluded = false, savedAt = 1_700_000_200_000L, startingMs = 4_000L,
        )
        assertEquals(draft, CatchupStore.draftOf(JSONObject(CatchupStore.draftJson(draft).toString())))
    }

    @Test
    fun damagedEntriesAreLeftOut() {
        val root = JSONObject("""{"pending":[{"id":"","track":"t"},{"id":"e","track":""},{"id":"e2","track":"t2","segments":[[0,15000]]}]}""")
        val state = CatchupStore.decode(root)
        assertEquals(1, state.pending.size)
        assertEquals(15_000L, state.pending.single().listenedMs)
    }
}
