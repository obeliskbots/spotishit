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

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

/**
 * Checks the rules that decide which queue rows playback starts: blank rows are never started,
 * unavailable rows are passed over only while the "Skip unavailable tracks" switch is on, and a
 * failed request moves on through the rest of the queue exactly once.
 */
class PlaybackTransitionGuardTest {

    @Test
    fun lateStreamResolutionLeavesTimeForAudioToStart() {
        assertFalse(PlaybackTransitionGuard.shouldFallBackEarly(9_017, false, false, routePreparedAfterMs = 8_962))
        assertTrue(PlaybackTransitionGuard.shouldFallBackEarly(16_962, false, false, routePreparedAfterMs = 8_962))
    }

    @Test
    fun repeatOnceTurnsOffAfterOneCompletionAndContinuousRepeatStaysOn() {
        val state = CurrentSongState()
        assertFalse(state.consumeTrackReplay())
        // Off -> Repeat list: the list starts again, the song does not repeat.
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
        assertTrue(state.repeatList)
        assertFalse(state.repeat.value)
        assertFalse(state.consumeTrackReplay())
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.ONCE, state.trackRepeat.value)
        assertFalse(state.repeatList)
        assertTrue(state.consumeTrackReplay())
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        assertFalse(state.consumeTrackReplay())
        state.cycleTrackRepeat()
        state.cycleTrackRepeat()
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
        assertTrue(state.consumeTrackReplay())
        assertTrue(state.consumeTrackReplay())
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        assertFalse(state.consumeTrackReplay())
    }

    @Test
    fun coldDirectStartKeepsWaitingPastEarlyFallback() {
        assertFalse(PlaybackTransitionGuard.shouldFallBackEarly(8_231L, directStarting = true, advertisementHold = false))
        assertEquals(PlaybackTransitionGuard.StartVerdict.WAITING, PlaybackTransitionGuard.startVerdict(8_231L, 0L, started = false))
        assertTrue(PlaybackTransitionGuard.shouldFallBackEarly(8_231L, directStarting = false, advertisementHold = false))
        assertFalse(PlaybackTransitionGuard.shouldFallBackEarly(8_231L, directStarting = false, advertisementHold = true))
        assertEquals(
            PlaybackTransitionGuard.StartVerdict.FAILED,
            PlaybackTransitionGuard.startVerdict(18_000L, 0L, started = false),
        )
    }

    @Test
    fun advertisementOutputGateArmsOnlyOnceForAHeldAdvertisement() {
        val request = "track:0123456789012345678901"
        assertFalse(SpotifyPlaybackGuard.shouldArmAdInterruptionGate(false, "", request))
        assertTrue(SpotifyPlaybackGuard.shouldArmAdInterruptionGate(true, "", request))
        assertFalse(SpotifyPlaybackGuard.shouldArmAdInterruptionGate(true, request, request))
    }

    @Test
    fun stalledStartFailsOnlyAfterTheStallLimit() {
        val verdict = PlaybackTransitionGuard::startVerdict
        assertEquals(PlaybackTransitionGuard.StartVerdict.WAITING, verdict(17999, 0, false))
        assertEquals(PlaybackTransitionGuard.StartVerdict.FAILED, verdict(18000, 0, false))
        assertEquals(PlaybackTransitionGuard.StartVerdict.WAITING, verdict(30000, 29000, false))
    }

    @Test
    fun confirmedAudioStartsTheRequestAtAnyTime() {
        assertEquals(PlaybackTransitionGuard.StartVerdict.STARTED, PlaybackTransitionGuard.startVerdict(500, 0, true))
        assertEquals(PlaybackTransitionGuard.StartVerdict.STARTED, PlaybackTransitionGuard.startVerdict(60000, 0, true))
    }

    @Test
    fun advancingAdvertisementIsNeverCutOff() {
        var lastProgress = 0L
        for (second in 1..180) {
            val now = second * 1000L
            lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed = true)
            assertEquals(
                PlaybackTransitionGuard.StartVerdict.WAITING,
                PlaybackTransitionGuard.startVerdict(now, lastProgress, started = false),
            )
        }
    }

    @Test
    fun frozenAdvertisementFailsEighteenSecondsAfterItsLastProgress() {
        var lastProgress = 0L
        for (second in 1..10) {
            val now = second * 1000L
            lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed = true)
        }
        assertEquals(10000L, lastProgress)
        assertEquals(
            PlaybackTransitionGuard.StartVerdict.WAITING,
            PlaybackTransitionGuard.startVerdict(27999, lastProgress, started = false),
        )
        assertEquals(
            PlaybackTransitionGuard.StartVerdict.FAILED,
            PlaybackTransitionGuard.startVerdict(28000, lastProgress, started = false),
        )
    }

    @Test
    fun stalledClockDoesNotMoveTheStartWindow() {
        assertEquals(5000L, PlaybackTransitionGuard.advanceStartClock(9000, 5000, progressed = false))
        assertEquals(9000L, PlaybackTransitionGuard.advanceStartClock(9000, 5000, progressed = true))
    }

    @Test
    fun aSearchThatMovesOnKeepsTheStartAndASilentSourceEndsIt() {
        // A source asked at once refuses after 14.6 s, its other account after 12.8 s more; the next
        // source is asked then and says nothing.
        val moves = listOf(0L, 14_600L, 27_400L)
        var lastProgress = 0L
        val endedAt = generateSequence(0L) { it + 200L }.first { now ->
            lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed = now in moves)
            PlaybackTransitionGuard.startVerdict(now, lastProgress, started = false) == PlaybackTransitionGuard.StartVerdict.FAILED
        }
        assertEquals(27_400L + PlaybackTransitionGuard.START_STALL_MS, endedAt)
    }

    @Test
    fun failureSelectionRespectsSwitchAndStopsWhenAllHaveFailed() {
        val queue = listOf(row(701), row(702))
        assertEquals(702, PlaybackTransitionGuard.afterFailure(queue, 701, 0, setOf(701), true)?.song?.id)
        assertNull(PlaybackTransitionGuard.afterFailure(queue, 701, 0, setOf(701), false))
        assertNull(PlaybackTransitionGuard.afterFailure(queue, 702, 1, setOf(701, 702), true))
    }

    @Test
    fun automaticAdvanceNeverReturnsTheRowThatEnded() {
        // Row 1 has just ended and row 2 has no source. With the ended row excluded nothing is playable,
        // so automatic advance stops; without the exclusion the ended row would be started again.
        val queue = listOf(row(1), noSource(2))
        assertNull(PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = true, excluded = setOf(1)))
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = true, excluded = emptySet())?.index)
    }

    @Test
    fun automaticAdvancePassesOverUnavailableRowsToTheNextPlayableOne() {
        val queue = listOf(row(1), noSource(2), row(3))
        assertEquals(2, PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = true, excluded = setOf(1))?.index)
        // With the switch off the unavailable row is the next request; it fails there and stops.
        assertEquals(1, PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = false, excluded = setOf(1))?.index)
    }

    @Test
    fun previousSkipsUnavailableRowsWhileTheSwitchIsOnAndStopsOnThemWhileOff() {
        val queue = listOf(row(1), noSource(2), row(3))
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 3, 2, false, skip = true, excluded = emptySet())?.index)
        assertEquals(1, PlaybackTransitionGuard.adjacent(queue, 3, 2, false, skip = false, excluded = emptySet())?.index)
    }

    @Test
    fun previousSkipsBlankRowsAndWrapsPastTheStart() {
        val queue = listOf(row(1), blank(2), row(3))
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 3, 2, false, skip = true, excluded = emptySet())?.index)
        assertEquals(2, PlaybackTransitionGuard.adjacent(queue, 1, 0, false, skip = true, excluded = emptySet())?.index)
    }

    @Test
    fun advertisementHoldsTheRequestOnlyWhileItsClockMovedWithinTheStallLimit() {
        assertTrue(PlaybackTransitionGuard.advertisementHoldsRequest(0L))
        assertTrue(PlaybackTransitionGuard.advertisementHoldsRequest(17999L))
        assertFalse(PlaybackTransitionGuard.advertisementHoldsRequest(18000L))
        assertFalse(PlaybackTransitionGuard.advertisementHoldsRequest(-1L))
    }

    @Test
    fun movingAdvertisementClockHoldsForAFullMinuteAndAFrozenOneReleasesAtTheLimit() {
        var now = 0L
        var lastProgress = 0L
        // An advertisement whose clock moves once a second for 120 s: the request keeps waiting throughout.
        while (now < 120_000L) {
            now += 1_000L
            lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed = true)
            assertEquals(PlaybackTransitionGuard.StartVerdict.WAITING, PlaybackTransitionGuard.startVerdict(now, lastProgress, started = false))
            assertTrue(PlaybackTransitionGuard.advertisementHoldsRequest(now - lastProgress))
        }
        // The clock freezes after 120 s. The hold ends 18 s after the last movement, and the start fails then.
        val frozenFrom = now
        while (now < frozenFrom + 17_000L) {
            now += 1_000L
            lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed = false)
            assertEquals(PlaybackTransitionGuard.StartVerdict.WAITING, PlaybackTransitionGuard.startVerdict(now, lastProgress, started = false))
        }
        now = 120_000L + 18_000L
        assertFalse(PlaybackTransitionGuard.advertisementHoldsRequest(now - lastProgress))
        assertEquals(PlaybackTransitionGuard.StartVerdict.FAILED, PlaybackTransitionGuard.startVerdict(now, lastProgress, started = false))
    }

    private fun row(
        id: Int,
        title: String = "Song $id",
        singer: String = "",
        cover: String = "",
        url: String = "spotify:track:$id",
        spotifyId: String = "",
        spotifyPlayable: Boolean? = null,
    ) = SongsModel(
        id = id,
        title = title,
        album = "",
        singer = singer,
        coverUri = cover,
        url = url,
        spotifyTrackId = spotifyId,
        spotifyPlayable = spotifyPlayable,
    )

    /** A row with no title, singer or artwork. */
    private fun blank(id: Int) = row(id, title = "", cover = "", spotifyId = "")

    /** A row with metadata but no source URL, so it cannot start. */
    private fun noSource(id: Int) = row(id, url = "")

    @Test
    fun blankRowHasNoTitleSingerOrArtwork() {
        assertTrue(PlaybackTransitionGuard.blank(blank(1)))
        assertFalse(PlaybackTransitionGuard.playable(blank(1)))
        assertFalse(PlaybackTransitionGuard.playable(row(2, title = "")))
    }

    @Test
    fun rowWithOnlySpotifyTrackIdIsBlankBecauseItHasNoMetadata() {
        val idOnly = row(3, title = "", spotifyId = "4WMdoLdaXyKO8cPjt5T0D1")
        assertTrue(PlaybackTransitionGuard.blank(idOnly))
        assertFalse(PlaybackTransitionGuard.playable(idOnly))
    }

    @Test
    fun rowWithArtworkOrSingerOnlyIsPlayable() {
        assertTrue(PlaybackTransitionGuard.playable(row(4, title = "", cover = "https://i.scdn.co/x")))
        val singerOnly = row(5, title = "", singer = "Artist")
        assertFalse(PlaybackTransitionGuard.blank(singerOnly))
        assertTrue(PlaybackTransitionGuard.playable(singerOnly))
    }

    @Test
    fun withoutBlankRowsRemovesOnlyBlankRows() {
        val queue = listOf(row(1), blank(2), row(3))
        val kept = PlaybackTransitionGuard.withoutBlankRows(queue)
        assertEquals(listOf(1, 3), kept.map { it.id })
        val clean = listOf(row(4), row(5))
        assertSame(clean, PlaybackTransitionGuard.withoutBlankRows(clean))
    }

    @Test
    fun forwardSkipsBlankRows() {
        val queue = listOf(row(1), blank(2), blank(3), row(4))
        val selection = PlaybackTransitionGuard.adjacent(queue, currentSongId = 1, fallbackIndex = 0, forward = true)
        assertEquals(3, selection?.index)
        assertEquals(4, selection?.song?.id)
    }

    @Test
    fun forwardWrapsToTheFirstPlayableRow() {
        val queue = listOf(row(1), row(2), blank(3))
        val selection = PlaybackTransitionGuard.adjacent(queue, currentSongId = 2, fallbackIndex = 1, forward = true)
        assertEquals(0, selection?.index)
    }

    @Test
    fun forwardWithoutWrapStopsAtTheEndOfTheList() {
        val queue = listOf(row(1), row(2), row(3))
        assertNull(PlaybackTransitionGuard.adjacent(queue, 3, 2, true, true, setOf(3), wrap = false))
        assertEquals(2, PlaybackTransitionGuard.adjacent(queue, 2, 1, true, true, setOf(2), wrap = false)?.index)
        // Repeat list (wrap) starts the list again from its first row.
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 3, 2, true, true, setOf(3), wrap = true)?.index)
    }

    @Test
    fun blankRowsAtTheEndOfTheListEndItWithoutWrap() {
        val queue = listOf(row(1), row(2), blank(3), blank(4))
        assertNull(PlaybackTransitionGuard.adjacent(queue, 2, 1, true, true, setOf(2), wrap = false))
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 2, 1, true, true, setOf(2))?.index)
    }

    @Test
    fun backwardStopsAtTheFirstPlayableRowWithoutWrap() {
        val queue = listOf(row(1), row(2), row(3))
        assertNull(PlaybackTransitionGuard.adjacent(queue, 1, 0, false, true, emptySet(), wrap = false))
        assertEquals(0, PlaybackTransitionGuard.adjacent(queue, 2, 1, false, true, emptySet(), wrap = false)?.index)
        assertEquals(2, PlaybackTransitionGuard.adjacent(queue, 1, 0, false, true, emptySet(), wrap = true)?.index)
        assertNull(PlaybackTransitionGuard.adjacent(listOf(blank(1), row(2)), 2, 1, false, true, emptySet(), wrap = false))
    }

    @Test
    fun backwardSkipsBlankRowsAndWraps() {
        val queue = listOf(blank(1), row(2), blank(3), row(4))
        val selection = PlaybackTransitionGuard.adjacent(queue, currentSongId = 2, fallbackIndex = 1, forward = false)
        assertEquals(3, selection?.index)
        val wrapped = PlaybackTransitionGuard.adjacent(queue, currentSongId = 4, fallbackIndex = 3, forward = true)
        assertEquals(1, wrapped?.index)
    }

    @Test
    fun queueWithNothingPlayableStops() {
        val queue = listOf(blank(1), blank(2), blank(3))
        assertNull(PlaybackTransitionGuard.adjacent(queue, currentSongId = 1, fallbackIndex = 0, forward = true))
        assertNull(PlaybackTransitionGuard.adjacent(queue, currentSongId = 1, fallbackIndex = 0, forward = false))
    }

    @Test
    fun emptyQueueReturnsNull() {
        assertNull(PlaybackTransitionGuard.adjacent(emptyList(), currentSongId = 1, fallbackIndex = 0, forward = true))
    }

    @Test
    fun unavailableRowIsSkippedOnlyWhileTheSwitchIsOn() {
        val queue = listOf(row(1), noSource(2), row(3))
        val on = PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = true, excluded = emptySet())
        assertEquals(2, on?.index)
        val off = PlaybackTransitionGuard.adjacent(queue, 1, 0, true, skip = false, excluded = emptySet())
        assertEquals(1, off?.index)
    }

    @Test
    fun spotifyNotPlayableFlagMakesARowUnavailable() {
        val blocked = row(6, spotifyPlayable = false)
        assertTrue(PlaybackTransitionGuard.unavailable(blocked))
        assertFalse(PlaybackTransitionGuard.playable(blocked, skip = true))
        assertTrue(PlaybackTransitionGuard.playable(blocked, skip = false))
    }

    @Test
    fun spotifyPlayableOrUnknownFlagKeepsARowAvailable() {
        assertFalse(PlaybackTransitionGuard.unavailable(row(8, spotifyPlayable = true)))
        assertFalse(PlaybackTransitionGuard.unavailable(row(9, spotifyPlayable = null)))
    }

    @Test
    fun rowThatFailedEarlierInTheSessionIsUnavailable() {
        val failed = row(7001)
        assertFalse(PlaybackTransitionGuard.unavailable(failed))
        PlaybackTransitionGuard.noteFailed(7001)
        assertTrue(PlaybackTransitionGuard.unavailable(failed))
        assertFalse(PlaybackTransitionGuard.playable(failed, skip = true))
    }

    @Test
    fun tapStartsARowThatFailedEarlierInTheSession() {
        val queue = listOf(row(7101), row(7102))
        PlaybackTransitionGuard.noteFailed(7101)
        // Automatic navigation passes over the failed row, but a tap on it plays it.
        assertTrue(PlaybackTransitionGuard.unavailable(queue[0]))
        assertFalse(PlaybackTransitionGuard.unavailableForTap(queue[0]))
        assertEquals(0, PlaybackTransitionGuard.tapIndex(queue, 0, skip = true))
        PlaybackTransitionGuard.clearFailed(7101)
        assertFalse(PlaybackTransitionGuard.unavailable(queue[0]))
    }

    @Test
    fun tappingACatalogUnavailableTrackKeepsTheRequestedRow() {
        val queue = listOf(row(7201, spotifyPlayable = false), row(7202))
        assertTrue(PlaybackTransitionGuard.unavailable(queue[0]))
        assertFalse(PlaybackTransitionGuard.unavailableForTap(queue[0]))
        assertEquals(0, PlaybackTransitionGuard.tapIndex(queue, 0, skip = true))
    }

    @Test
    fun afterFailureMovesOnThroughTheRunAndStopsOnceNothingIsLeft() {
        val queue = listOf(row(1), row(2), row(3))
        val first = PlaybackTransitionGuard.afterFailure(queue, 1, 0, setOf(1))
        assertEquals(1, first?.index)
        val second = PlaybackTransitionGuard.afterFailure(queue, 2, 1, setOf(1, 2))
        assertEquals(2, second?.index)
        assertNull(PlaybackTransitionGuard.afterFailure(queue, 3, 2, setOf(1, 2, 3)))
    }

    @Test
    fun afterFailureSkipsUnavailableRowsEvenWhenTheSwitchIsOff() {
        val queue = listOf(row(11), noSource(12), row(13))
        assertEquals(2, PlaybackTransitionGuard.afterFailure(queue, 11, 0, setOf(11))?.index)
        val off = PlaybackTransitionGuard.adjacent(queue, 11, 0, true, skip = false, excluded = emptySet())
        assertEquals(1, off?.index)
    }

    @Test
    fun afterFailureNeverReturnsABlankRow() {
        val queue = listOf(row(21), blank(22), row(23))
        assertEquals(2, PlaybackTransitionGuard.afterFailure(queue, 21, 0, setOf(21))?.index)
    }

    @Test
    fun tapOnPlayableRowPlaysItself() {
        val queue = listOf(row(1), row(2))
        assertEquals(0, PlaybackTransitionGuard.tapIndex(queue, 0, skip = true))
        assertEquals(1, PlaybackTransitionGuard.tapIndex(queue, 1, skip = false))
    }

    @Test
    fun tapOnUnavailableRowPlaysTheNextPlayableRowWhileTheSwitchIsOn() {
        val queue = listOf(row(1), noSource(2), row(3))
        assertEquals(2, PlaybackTransitionGuard.tapIndex(queue, 1, skip = true))
        assertEquals(1, PlaybackTransitionGuard.tapIndex(queue, 1, skip = false))
    }

    @Test
    fun tapOnUnavailableRowWithNoPlayableRowAfterItDoesNothing() {
        val queue = listOf(row(1), noSource(2))
        assertNull(PlaybackTransitionGuard.tapIndex(queue, 1, skip = true))
    }

    @Test
    fun tapOnBlankOrOutOfRangeRowDoesNothing() {
        assertNull(PlaybackTransitionGuard.tapIndex(listOf(blank(1)), 0, skip = false))
        assertNull(PlaybackTransitionGuard.tapIndex(listOf(row(2)), 5, skip = true))
    }

    @Test
    fun firstPlayableIndexFollowsTheSwitch() {
        val queue = listOf(noSource(1), row(2))
        assertEquals(1, PlaybackTransitionGuard.firstPlayableIndex(queue, skip = true))
        assertEquals(0, PlaybackTransitionGuard.firstPlayableIndex(queue, skip = false))
        assertEquals(-1, PlaybackTransitionGuard.firstPlayableIndex(listOf(blank(1), blank(2)), skip = false))
    }

    @After
    fun clearSavedCopies() {
        PlaybackTransitionGuard.installSavedCopyCheck { false }
        PlaybackTransitionGuard.installOfflineChecks(offline = { false }, completeCopy = { false })
    }

    @Test
    fun offlineModePassesOverSongsWithNoCopyWhateverTheSwitch() {
        savedCopiesFor(3)
        PlaybackTransitionGuard.installOfflineChecks(offline = { true }, completeCopy = { it.id == 5 })
        val queue = listOf(row(1), row(2), row(3), row(4), row(5))
        assertTrue(PlaybackTransitionGuard.offlineMissing(queue[1]))
        assertFalse(PlaybackTransitionGuard.offlineMissing(queue[2]))
        assertFalse(PlaybackTransitionGuard.offlineMissing(queue[4]))
        for (skip in listOf(true, false)) {
            assertEquals(
                PlaybackTransitionGuard.Selection(2, queue[2]),
                PlaybackTransitionGuard.adjacent(queue, 1, 0, forward = true, skip = skip, excluded = emptySet()),
            )
            assertEquals(
                PlaybackTransitionGuard.Selection(4, queue[4]),
                PlaybackTransitionGuard.adjacent(queue, 3, 2, forward = true, skip = skip, excluded = emptySet(), wrap = false),
            )
            // Nothing with a copy follows the last saved song, so the list ends.
            assertNull(PlaybackTransitionGuard.adjacent(queue, 5, 4, forward = true, skip = skip, excluded = emptySet(), wrap = false))
        }
    }

    @Test
    fun onlineEverySongStaysPlayable() {
        PlaybackTransitionGuard.installOfflineChecks(offline = { false }, completeCopy = { false })
        val song = row(2)
        assertFalse(PlaybackTransitionGuard.offlineMissing(song))
        assertTrue(PlaybackTransitionGuard.playable(song, skip = true))
    }

    @Test
    fun aSavedCopyIsLookedForOnlyWhenItDecidesTheAnswer() {
        // The lookup searches the downloads and the cache; a list of thousands of songs is checked
        // on the main thread when Play is pressed.
        var lookups = 0
        PlaybackTransitionGuard.installSavedCopyCheck { lookups++; false }
        val list = List(3_000) { row(it + 1) }
        assertTrue(list.all { PlaybackTransitionGuard.playable(it, skip = true) })
        assertEquals(0, lookups)
        assertFalse(PlaybackTransitionGuard.playable(noSource(1), skip = true))
        assertEquals(1, lookups)
        PlaybackTransitionGuard.installOfflineChecks(offline = { true }, completeCopy = { true })
        assertTrue(list.all { PlaybackTransitionGuard.playable(it, skip = true) })
        assertEquals(1, lookups)
    }

    @Test
    fun localFilesPlayInOfflineMode() {
        PlaybackTransitionGuard.installOfflineChecks(offline = { true }, completeCopy = { false })
        val local = row(7, url = "content://media/external/audio/media/7")
        assertFalse(PlaybackTransitionGuard.offlineMissing(local))
    }

    /** Makes the rows whose ids are in [ids] have a saved copy. */
    private fun savedCopiesFor(vararg ids: Int) {
        val set = ids.toSet()
        PlaybackTransitionGuard.installSavedCopyCheck { it.id in set }
    }

    @Test
    fun savedCopyPlaysWithTheSwitchOnEvenWhenSpotifyMarksTheTrackUnplayable() {
        savedCopiesFor(2)
        val unplayable = row(2, spotifyPlayable = false)
        assertTrue(PlaybackTransitionGuard.hasSavedCopy(unplayable))
        assertFalse(PlaybackTransitionGuard.unavailable(unplayable))
        assertTrue(PlaybackTransitionGuard.playable(unplayable, skip = true))
    }

    @Test
    fun savedCopyIsTheTapTargetAndTheNextStepUnderTheSwitch() {
        savedCopiesFor(2)
        val queue = listOf(row(1), row(2, spotifyPlayable = false), row(3))
        assertEquals(1, PlaybackTransitionGuard.tapIndex(queue, 1, skip = true))
        assertEquals(
            PlaybackTransitionGuard.Selection(1, queue[1]),
            PlaybackTransitionGuard.adjacent(queue, 1, 0, forward = true, skip = true, excluded = emptySet()),
        )
        assertEquals(1, PlaybackTransitionGuard.firstPlayableIndex(listOf(noSource(9), queue[1]), skip = true))
    }

    @Test
    fun savedCopyPlaysAfterAFailedStartAndWithoutASourceUrl() {
        savedCopiesFor(7004, 7005)
        PlaybackTransitionGuard.noteFailed(7004)
        assertTrue(PlaybackTransitionGuard.playable(row(7004), skip = true))
        assertTrue(PlaybackTransitionGuard.playable(noSource(7005), skip = true))
    }

    @Test
    fun rowWithoutASavedCopyKeepsTheSwitchRules() {
        savedCopiesFor(7)
        val unplayable = row(8, spotifyPlayable = false)
        assertFalse(PlaybackTransitionGuard.hasSavedCopy(unplayable))
        assertFalse(PlaybackTransitionGuard.playable(unplayable, skip = true))
        assertTrue(PlaybackTransitionGuard.playable(unplayable, skip = false))
        assertEquals(0, PlaybackTransitionGuard.tapIndex(listOf(unplayable), 0, skip = true))
    }

    @Test
    fun blankRowIsNeverPlayableEvenWithASavedCopy() {
        savedCopiesFor(1)
        assertFalse(PlaybackTransitionGuard.playable(blank(1), skip = false))
        assertFalse(PlaybackTransitionGuard.unavailable(blank(1)))
    }

    @Test
    fun nowPlayingNeverMatchesARowWithoutTitleArtworkOrTrackId() {
        assertTrue(PlaybackTransitionGuard.isCurrent(row(5), 5))
        assertFalse(PlaybackTransitionGuard.isCurrent(blank(6), 6))
        assertFalse(PlaybackTransitionGuard.isCurrent(blank(0), 0))
        assertFalse(PlaybackTransitionGuard.isCurrent(row(5), 6))
        assertTrue(PlaybackTransitionGuard.isCurrent(row(7, title = "", spotifyId = "4WMdoLdaXyKO8cPjt5T0D1"), 7))
        assertTrue(PlaybackTransitionGuard.isCurrent(row(8, title = "", cover = "https://i.scdn.co/x"), 8))
    }
}
