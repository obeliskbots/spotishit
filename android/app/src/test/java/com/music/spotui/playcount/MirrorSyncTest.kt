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

import com.music.spotui.connect.ConnectRepeatMode
import com.music.spotui.playcount.OptionSync.Step
import com.music.spotui.playcount.OwnStarts.Match
import com.music.spotui.playcount.TrackPlaybackCommand.Follow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules that keep the play count page, and with it the other Spotify devices, in step with
 * Spotishit. The sequences are the ones a desktop caused on 2026-12-21, when its commands were lost.
 */
class MirrorSyncTest {
    private val before = "spotify:track:4BtmxUtGTm1Fo4jXrBbjD1"
    private val song = "spotify:track:3acaGdJ1lTl4WxobCEuhoG"
    private val after = "spotify:track:1YsAmpDflZAs6uYOYEuUSp"
    private val far = "spotify:track:0Vh6cpiUZvwUvRKkNpDSZt"
    private val queue = listOf(before, song, after, far)

    private fun same(paused: Boolean = false, seek: Long? = null, back: String? = null) =
        TrackPlaybackCommand(song, paused, seek, stateId = "3f1eaa4d", prevStateId = "3f1eaa4d", skipPrevUri = back)

    private fun follow(command: TrackPlaybackCommand, position: Long, playing: Boolean = true, local: String = song, list: String? = null) =
        TrackPlaybackCommand.follow(
            command, local, playing, position,
            nextUri = queue.getOrNull(queue.indexOf(local) + 1), previousUri = queue.getOrNull(queue.indexOf(local) - 1),
            pageNearEnd = false, ownList = list, queue = queue,
        )

    /** The start at 19:22:32.9 was answered at 33.5; a skip back came at 37.6 and 38.9, a pause at 40.8. */
    @Test
    fun commandsRightAfterAStartAreFollowed() {
        val starts = OwnStarts()
        starts.sent(song, 0L, null, now = 32_917L)
        val answer = TrackPlaybackCommand(song, false, null, stateId = "3f1eaa4d", prevStateId = "2b2be8e4")
        assertEquals("the answer to the start", Match.ANSWER, starts.match(answer, 33_473L))

        val back = same(seek = 0L)
        assertEquals(Match.NONE, starts.match(back, 37_595L))
        assertEquals(Follow.Seek(0L), follow(back, position = 4_600L))
        assertEquals(Match.NONE, starts.match(back, 38_900L))
        assertEquals("a second skip back leads to the song before", Follow.Previous, follow(back, position = 1_300L))

        val pause = same(paused = true)
        assertEquals(Match.NONE, starts.match(pause, 40_750L))
        assertEquals(Follow.Pause, follow(pause, position = 7_600L))
    }

    @Test
    fun aStartIsAnsweredOnceAndOnlyByItsOwnSong() {
        val starts = OwnStarts()
        starts.sent(song, 7_982L, null, now = 1_000L)
        assertEquals("a pause is never an answer", Match.NONE, starts.match(TrackPlaybackCommand(song, true, null), 1_100L))
        assertEquals("another position is a seek", Match.NONE, starts.match(TrackPlaybackCommand(song, false, 60_000L), 1_100L))
        assertEquals(Match.ANSWER, starts.match(TrackPlaybackCommand(song, false, 7_982L), 1_200L))
        assertEquals(Match.NONE, starts.match(TrackPlaybackCommand(song, false, 7_982L), 1_300L))

        starts.sent(song, 0L, null, now = 2_000L)
        starts.replied(song, at = 2_000L, reply = true, now = 2_300L)
        starts.landed(song, now = 2_400L)
        assertEquals("the page plays it, so the answer has come", Match.NONE, starts.match(TrackPlaybackCommand(song, false, null), 3_500L))

        starts.sent(song, 0L, null, now = 3_000L)
        starts.replied(song, at = 3_000L, reply = true)
        assertEquals("a start that was never answered", Match.NONE, starts.match(TrackPlaybackCommand(song, false, null), 12_000L))
    }

    /** The page can go on to a song by itself while the start of it is under way; the answer comes after that. */
    @Test
    fun aSongThePageCameToByItselfDoesNotAnswerItsStart() {
        val answer = TrackPlaybackCommand(song, false, null, contextUri = "spotify:playlist:x")
        val starts = OwnStarts()
        starts.sent(song, 400L, "spotify:playlist:x", now = 1_000L)
        starts.landed(song, now = 1_300L)
        assertEquals("Spotify has not replied yet", Match.ANSWER, starts.match(answer, 7_000L))

        starts.sent(song, 400L, "spotify:playlist:x", now = 10_000L)
        starts.landed(song, now = 10_300L)
        starts.replied(song, at = 10_000L, reply = true, now = 15_000L)
        assertEquals("a moment after the reply", Match.ANSWER, starts.match(answer, 15_500L))

        starts.sent(song, 400L, "spotify:playlist:x", now = 20_000L)
        starts.landed(song, now = 20_300L)
        starts.replied(song, at = 20_000L, reply = true, now = 25_000L)
        assertEquals("long after it: picked again on another device", Match.NONE, starts.match(answer, 26_500L))
    }

    /** The second try is answered first; the answer to the first one is still told apart after that. */
    @Test
    fun ofTwoTriesTheOneFromThatPositionIsAnswered() {
        val starts = OwnStarts()
        starts.sent(song, 30L, null, now = 1_000L)
        starts.replied(song, at = 1_000L, reply = false, now = 8_000L)
        starts.sent(song, 9_200L, null, now = 10_000L)
        assertEquals(Match.ANSWER, starts.match(TrackPlaybackCommand(song, false, null), 10_400L))
        assertEquals(Match.ANSWER, starts.match(TrackPlaybackCommand(song, false, 9_200L), 10_900L))
        assertEquals(Match.NONE, starts.match(TrackPlaybackCommand(song, false, 9_200L), 11_000L))
    }

    /** Two quick skips in Spotishit: the answer to the first start arrives after the second was sent. */
    @Test
    fun aLateAnswerDoesNotTakeSpotishitBack() {
        val starts = OwnStarts()
        starts.sent(song, 0L, "spotify:playlist:x", now = 1_000L)
        starts.sent(after, 0L, "spotify:playlist:x", now = 1_500L)
        val late = TrackPlaybackCommand(song, false, null, contextUri = "spotify:playlist:x", move = TrackPlaybackCommand.Move.NEXT)
        assertEquals(Match.ANSWER, starts.match(late, 1_600L))
        assertEquals(Match.ANSWER, starts.match(TrackPlaybackCommand(after, false, null), 1_900L))
    }

    /**
     * On 2026-12-23 the connection was lost at a skip. The request for that song reached Spotify
     * 31 seconds later, when Spotishit played another song, which its answer then skipped.
     */
    @Test
    fun theAnswerToAStartThatWasHeldUpOfflineIsNotFollowed() {
        val starts = OwnStarts()
        starts.sent(song, 10L, "spotify:playlist:x", now = 3_091L)
        starts.clear()
        starts.replied(song, at = 3_091L, reply = false)
        val late = TrackPlaybackCommand(
            song, false, null, move = TrackPlaybackCommand.Move.NEXT, contextUri = "spotify:playlist:x",
            stateId = "038806f6", prevStateId = "e461c6d6",
        )
        assertEquals(Match.ANSWER, starts.match(late, 34_095L))
        assertEquals("a later skip to it on another device", Match.NONE, starts.match(late, 40_000L))
    }

    /** The song was started a second time once the phone was online, and has played for a while. */
    @Test
    fun aHeldUpStartDoesNotMoveTheSongBackAndLeavesOtherDevicesInControl() {
        val starts = OwnStarts()
        starts.sent(song, 0L, null, now = 1_000L)
        starts.replied(song, at = 1_000L, reply = false)
        starts.sent(song, 21_000L, null, now = 22_000L)
        starts.replied(song, at = 22_000L, reply = true)
        starts.landed(song, now = 22_900L)

        assertEquals("a resume on another device", Match.NONE, starts.match(same(), 40_000L))
        val late = TrackPlaybackCommand(song, false, 0L, stateId = "038806f6", prevStateId = "3f1eaa4d")
        assertEquals(Match.ANSWER, starts.match(late, 45_000L))
        assertEquals("too old to be on its way", Match.NONE, OwnStarts().run {
            sent(song, 0L, null, now = 1_000L)
            replied(song, at = 1_000L, reply = false)
            match(late, 200_000L)
        })
    }

    @Test
    fun aListThatLeadsToAnotherSongIsRecognised() {
        val starts = OwnStarts()
        starts.sent(song, 0L, "spotify:playlist:x", now = 1_000L)
        val skip = TrackPlaybackCommand(far, false, null, move = TrackPlaybackCommand.Move.NEXT, contextUri = "spotify:playlist:x")
        assertEquals("a skip on another device", Match.NONE, starts.match(skip, 1_200L))
        val wrong = TrackPlaybackCommand(far, false, null, contextUri = "spotify:playlist:x")
        assertEquals(Match.WRONG_SONG_OF_LIST, starts.match(wrong, 1_300L))
        assertEquals(Match.NONE, starts.match(wrong, 1_400L))
    }

    /** On 2026-12-22 five starts in a row were answered so, and each one skipped Spotishit's song. */
    @Test
    fun aSongStartedAloneThatLeadsToAnotherSongIsNotASkip() {
        val starts = OwnStarts()
        val wrong = TrackPlaybackCommand(far, false, null, contextUri = song)
        starts.sent(song, 0L, null, now = 1_000L)
        assertEquals(Match.WRONG_SONG, starts.match(wrong, 1_400L))

        starts.sent(song, 0L, null, now = 2_000L)
        starts.landed(song, now = 2_400L)
        assertEquals("a step past the song once it plays", Match.NONE, starts.match(wrong, 2_600L))
        assertEquals(Follow.Next, follow(wrong, position = 600L))

        starts.sent(song, 0L, null, now = 3_000L)
        starts.landed(song, now = 3_008L)
        assertEquals("the page still reported the start before", Match.WRONG_SONG, starts.match(wrong, 3_700L))
    }

    /** Spotify can answer a start with an advertisement item, which plays before the song asked for. */
    @Test
    fun anAdvertisementBeforeTheSongLeavesTheStartOpen() {
        val starts = OwnStarts()
        starts.sent(song, 0L, "spotify:playlist:x", now = 1_000L)
        val ad = TrackPlaybackCommand("spotify:ad:000000014a22be2d0000000000000000", false, null, contextUri = "spotify:playlist:x")
        assertEquals(Match.NONE, starts.match(ad, 1_300L))
        assertEquals(Match.ANSWER, starts.match(TrackPlaybackCommand(song, false, null, contextUri = "spotify:playlist:x"), 6_000L))
    }

    /** At 19:22:30 and 31.9 the skip back came while paused at the beginning. */
    @Test
    fun aSkipBackWhilePausedAtTheStartLeadsToTheSongBefore() {
        assertEquals(Follow.Previous, follow(same(paused = true, seek = 0L), position = 0L, playing = false))
        assertEquals("a page that knows the song before names it itself", Follow.None, follow(same(seek = 0L, back = before), position = 1_000L))
    }

    /** The page can still be on the song before while Spotishit's next song is on its way to it. */
    @Test
    fun aPauseIsForWhatIsHeardWhicheverSongThePageShows() {
        assertEquals(Follow.Pause, follow(same(paused = true), position = 500L, local = after))
        assertEquals(Follow.Resume, follow(same(), position = 500L, local = after, playing = false))
        assertEquals("shuffle or repeat changed", Follow.None, follow(same(), position = 500L, local = after))
        assertEquals("a pause that comes with another song", Follow.None, follow(TrackPlaybackCommand(far, true, null, stateId = "a", prevStateId = "b"), 500L))
    }

    @Test
    fun songsOfThePagesListAreRowsOfSpotishitsQueue() {
        val list = "spotify:playlist:x"
        fun to(uri: String, context: String = list) = TrackPlaybackCommand(uri, false, null, stateId = "n", prevStateId = "o", contextUri = context, following = listOf(uri))
        assertEquals(Follow.Next, follow(to(after), 30_000L, list = list))
        assertEquals(Follow.Previous, follow(to(before), 30_000L, list = list))
        assertEquals("a tap in the desktop's queue", Follow.Play(far, 0L, false), follow(to(far), 30_000L, list = list))
        val other = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        assertEquals(
            "a song of the playlist the queue does not hold",
            Follow.Play(other, 0L, false, contextUri = list, following = listOf(other)), follow(to(other), 30_000L, list = list),
        )
        assertEquals("the end of the list", Follow.Next, follow(to(other).copy(suggested = true), 30_000L, list = list))
    }

    @Test
    fun thePageGetsTheQueueAroundTheSong() {
        val list = MirrorList.of(song, queue + "content://file", 1, "spotify:playlist:x")!!
        assertEquals(MirrorList("spotify:playlist:x", queue, 1), list)
        assertEquals("an artist's own list is only their top songs", song, MirrorList.of(song, queue, 1, "spotify:artist:x")!!.contextUri)
        assertEquals("a stale row", 1, MirrorList.of(song, queue, 3, null)!!.index)
        assertNull("nothing around it", MirrorList.of(song, listOf(song), 0, null))
        assertNull("not in the queue", MirrorList.of("spotify:track:0VjIjW4GlUZAMYd2vXMi3b", queue, 0, null))
        val long = MirrorList.of(song, List(400) { before } + song + List(400) { after }, 400, null)!!
        assertEquals(MirrorList.BEFORE + 1 + MirrorList.AFTER, long.tracks.size)
        assertEquals(song, long.tracks[long.index])
    }

    private val off = PageOptions(false, 0)
    private val shuffled = PageOptions(true, 0)
    private val repeated = PageOptions(false, 1)

    @Test
    fun shuffleAndRepeatFollowTheSideThatChangedThem() {
        val sync = OptionSync()
        assertEquals(Step.None, sync.step(off, off, 0L))
        assertEquals("shuffle on the desktop", Step.ToLocal(shuffled), sync.step(shuffled, off, 1_000L))
        assertEquals("on its way", Step.None, sync.step(shuffled, off, 1_500L))
        assertEquals(Step.None, sync.step(shuffled, shuffled, 2_000L))
        assertEquals("repeat in Spotishit", Step.ToPage(PageOptions(true, 1)), sync.step(shuffled, PageOptions(true, 1), 3_000L))
        assertEquals(Step.None, sync.step(PageOptions(true, 1), PageOptions(true, 1), 3_400L))
        assertEquals("both off again on the desktop", Step.ToLocal(off), sync.step(off, PageOptions(true, 1), 4_000L))
    }

    @Test
    fun changesOnTheDesktopFollowEachOtherWhileSpotishitIsNotRead() {
        // As logged on 2026-12-21: paused, Spotishit is not sampled, so no state ever shows both alike.
        val sync = OptionSync()
        assertEquals(Step.None, sync.step(off, off, 0L))
        assertEquals("shuffle on", Step.ToLocal(shuffled), sync.step(shuffled, off, 1_000L))
        assertEquals("shuffle off", Step.ToLocal(off), sync.step(off, shuffled, 3_500L))
        assertEquals("repeat the list", Step.ToLocal(repeated), sync.step(repeated, off, 6_000L))
        assertEquals("repeat one", Step.ToLocal(PageOptions(false, 2)), sync.step(PageOptions(false, 2), repeated, 8_000L))
        assertEquals("shuffle before Spotishit shows it", Step.ToLocal(PageOptions(true, 2)), sync.step(PageOptions(true, 2), repeated, 8_300L))
    }

    /** The page runs one request after the other and reports its state after each of them. */
    @Test
    fun aHalfAnsweredRequestDoesNotChangeSpotishit() {
        val both = PageOptions(true, 1)
        val sync = OptionSync()
        assertEquals(Step.None, sync.step(off, off, 0L))
        assertEquals("shuffle and repeat in Spotishit", Step.ToPage(both), sync.step(off, both, 1_000L))
        assertEquals("shuffle is set, repeat follows", Step.None, sync.step(shuffled, both, 1_200L))
        assertEquals(Step.None, sync.step(both, both, 1_400L))

        assertEquals("repeat pressed", Step.ToPage(repeated), sync.apply { reset(); step(off, off, 5_000L) }.step(off, repeated, 6_000L))
        assertEquals("and again", Step.ToPage(PageOptions(false, 2)), sync.step(off, PageOptions(false, 2), 6_300L))
        assertEquals("the answer to the first press", Step.None, sync.step(repeated, PageOptions(false, 2), 6_500L))
        assertEquals(Step.None, sync.step(PageOptions(false, 2), PageOptions(false, 2), 6_700L))
        assertEquals("repeat off on the desktop", Step.ToLocal(off), sync.step(off, PageOptions(false, 2), 8_000L))
    }

    /** Shuffle is switched on and off again before the page has shown the first of the two. */
    @Test
    fun aSettingThatWasTakenBackIsNotARequestOfAnotherApp() {
        val sync = OptionSync()
        assertEquals(Step.None, sync.step(off, off, 0L))
        assertEquals(Step.ToPage(shuffled), sync.step(off, shuffled, 1_000L))
        assertEquals("taken back", Step.None, sync.step(off, off, 1_300L))
        assertEquals("the page shows the first request", Step.ToPage(off), sync.step(shuffled, off, 1_400L))
        assertEquals(Step.None, sync.step(off, off, 1_600L))
        assertEquals("shuffle on the desktop", Step.ToLocal(shuffled), sync.step(shuffled, off, 9_000L))
    }

    @Test
    fun aSettingThePageDoesNotShowYetIsAskedForAgain() {
        val sync = OptionSync()
        assertEquals(Step.ToPage(shuffled), sync.apply { step(off, off, 0L) }.step(off, shuffled, 1_000L))
        assertEquals(Step.ToPage(repeated), sync.step(off, repeated, 1_300L))
        assertTrue("shuffle was asked for and is not wanted any more", sync.needs(off, repeated) { it.shuffle })
        assertTrue(sync.needs(off, repeated) { it.repeat })
        assertFalse("nothing asked for", OptionSync().needs(off, repeated) { it.shuffle })
    }

    @Test
    fun aSettingThePageDoesNotTakeStaysInSpotishit() {
        val both = PageOptions(true, 1)
        val sync = OptionSync()
        assertEquals(Step.None, sync.step(off, off, 0L))
        assertEquals(Step.ToPage(both), sync.step(off, both, 1_000L))
        assertEquals(Step.None, sync.step(shuffled, both, 1_200L))
        val steps = (3_100L..20_000L step 1_000L).map { sync.step(shuffled, both, it) }
        assertEquals("asked again, at most three times in all", listOf<Step>(Step.ToPage(both), Step.ToPage(both)), steps.filter { it != Step.None })
    }

    @Test
    fun aSkipWithShuffleOnGoesToThePagesSong() {
        val queue = listOf("a", "b", "c", "d")
        assertEquals(1, MirrorList.nextRow("d", queue, 0, shuffled = false))
        assertEquals(3, MirrorList.nextRow("d", queue, 0, shuffled = true))
        assertEquals("a song Spotishit does not hold", 1, MirrorList.nextRow("x", queue, 0, shuffled = true))
        assertEquals("a song already played", 3, MirrorList.nextRow("a", queue, 2, shuffled = true))
    }

    @Test
    fun aPageThatOnlyLoadsIsStartedAgain() {
        assertFalse(PlayCountRules.stalled(0L, 100_000L))
        assertFalse(PlayCountRules.stalled(90_000L, 100_000L))
        assertTrue(PlayCountRules.stalled(80_000L, 100_000L))
    }

    @Test
    fun aNewStartTakesSpotishitsSettingsAndRefusalsEnd() {
        val sync = OptionSync()
        assertEquals("nothing agreed yet", Step.ToPage(off), sync.step(repeated, off, 0L))
        assertEquals(Step.ToPage(off), sync.step(repeated, off, 3_000L))
        assertEquals(Step.ToPage(off), sync.step(repeated, off, 6_000L))
        assertEquals("the page does not take it", Step.None, sync.step(repeated, off, 9_000L))
        assertEquals(Step.None, sync.step(null, off, 9_000L))

        sync.reset()
        sync.step(off, off, 10_000L)
        assertEquals(Step.ToLocal(repeated), sync.step(repeated, off, 11_000L))
        assertEquals("Spotishit kept its own setting, so the page shows that", Step.ToPage(off), sync.step(repeated, off, 14_000L))
    }

    @Test
    fun repeatIsNumberedDifferentlyOnThePage() {
        assertEquals(1, PageOptions.of(false, ConnectRepeatMode.CONTEXT).repeat)
        assertEquals(2, PageOptions.of(false, ConnectRepeatMode.TRACK).repeat)
        for (mode in listOf(ConnectRepeatMode.OFF, ConnectRepeatMode.CONTEXT, ConnectRepeatMode.TRACK)) {
            assertEquals(mode, PageOptions.of(true, mode).connectRepeat)
        }
    }

    @Test
    fun loadingAndTheEndOfASongDoNotPauseThePage() {
        assertTrue(PlayCountRules.loadingCounts(1_000L, 3_000L))
        assertFalse(PlayCountRules.loadingCounts(1_000L, 7_000L))
        assertFalse(PlayCountRules.loadingCounts(0L, 3_000L))
        assertTrue(PlayCountRules.aheadOfLocal(after, after, 4_000L))
        assertFalse("in the middle of the song", PlayCountRules.aheadOfLocal(after, after, 60_000L))
        assertFalse(PlayCountRules.aheadOfLocal(far, after, 4_000L))
    }
}
