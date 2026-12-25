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
import com.music.spotui.connect.ConnectResult
import com.music.spotui.playcount.SimSpotify.Fate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listening sessions that follow a script, one for each difference between the Spotify history and
 * what was heard that the random sessions of [CountSimulatorTest] found. Where the moment matters,
 * a script runs with many of them.
 */
class CountScenarioTest {
    /** One session on a phone where nothing goes wrong by itself. */
    private class Script(seed: Long) {
        val weather = SimWeather.clear()
        val phone = SimPhone(seed, weather, traced = true)
        val player = phone.player
        val spotify = phone.spotify

        /** [count] songs of two to five minutes whose recording in Spotishit is longer than Spotify's by [apart] ms. */
        fun songs(count: Int, apart: LongRange = -300L..300L): List<SimSong> =
            phone.tracks.filter { it.pageMs >= 110_000L && it.localMs - it.pageMs in apart }.take(count).also { assertEquals(count, it.size) }

        fun play(songs: List<SimSong>) = player.startList(songs, 0, "spotify:playlist:test")

        fun pass(seconds: Double) = phone.time.pass((seconds * 1_000).toLong())

        fun check(what: String, right: Boolean) = assertTrue(what + "\n" + phone.trace.joinToString("\n"), right)
    }

    /**
     * Runs [script] and asserts that Spotify then has [plays] plays of 30 seconds, without a
     * difference between its history and what was heard.
     */
    private fun history(plays: Int, seed: Long = 11L, script: Script.() -> Unit) = Script(seed).run {
        script()
        player.pause()
        phone.night()
        val found = phone.faults + SimHistory.compare(phone)
        check("$found", found.isEmpty())
        val counted = spotify.ledger.plays.count { it.songMs >= 30_000L }
        check("$counted plays instead of $plays", counted == plays)
    }

    private fun assertRepeats(apart: LongRange) = (1L..20L).forEach { seed ->
        history(plays = 5, seed) {
            play(songs(1, apart) + songs(4))
            pass(20.0)
            player.setRepeat(ConnectRepeatMode.TRACK)
            while (player.ledger.plays.size < 5) pass(1.0)
            pass(50.0)
        }
    }

    @Test
    fun aSongThatRepeatsStandsThereOncePerListen() = assertRepeats(-300L..300L)

    /** Spotishit begins the song again before the page is at the end of it. */
    @Test
    fun aShorterRecordingThatRepeatsStandsThereOncePerListen() = assertRepeats(-6_000L..-2_000L)

    /** The page begins the song again before Spotishit is at the end of it. */
    @Test
    fun aLongerRecordingThatRepeatsStandsThereOncePerListen() = assertRepeats(2_000L..7_000L)

    @Test
    fun aSongThatFollowsItselfInTheQueueIsTwoListens() = history(plays = 3) {
        val (one, two) = songs(2)
        player.crossfadeMs = 9_000L
        play(listOf(one, one, two))
        while (player.song !== two) pass(1.0)
        pass(45.0)
    }

    @Test
    fun aSkipBackAndForwardAgainKeepsThePageOnTheSong() {
        for (there in 1..8) for (back in 1..8) history(plays = 2) {
            play(songs(5))
            pass(60.0)
            player.skip(true)
            pass(there * 0.35)
            player.skip(false)
            pass(back * 0.35)
            player.skip(true)
            pass(60.0)
        }
    }

    @Test
    fun aSkipThatIsTakenBackAtOnceKeepsThePageOnTheSong() {
        for (step in 1..20) history(plays = 2) {
            play(songs(5))
            pass(60.0)
            player.skip(true)
            pass(step * 0.1)
            player.skip(false)
            pass(60.0)
        }
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterThePageEnded() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        spotify.gone("renderer ended")
        pass(50.0)
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterALongPause() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        player.pause()
        pass(1_200.0)
        player.play()
        pass(50.0)
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterTheProcessEnded() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        phone.killProcess()
        pass(30.0)
        phone.startProcess()
        pass(5.0)
        player.play()
        pass(50.0)
    }

    /** The app is open again for a few minutes before the song goes on. */
    @Test
    fun aCountedSongIsNotCountedAgainWhenItGoesOnLongAfterTheProcessStarted() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        phone.killProcess()
        pass(30.0)
        phone.startProcess()
        pass(300.0)
        player.play()
        pass(50.0)
    }

    /** What was heard after the clock was set back is saved as well before the process ends. */
    @Test
    fun aListenIsKeptWhenTheClockWasSetBack() = history(plays = 1) {
        phone.setOnline(false)
        pass(16.0)
        play(songs(3))
        pass(9.0)
        phone.time.clockSetBy = -3_600_000L
        pass(60.0)
        phone.killProcess()
        pass(30.0)
    }

    /** Another account signs in while a song plays: the page of the account before closes, and a new one takes its place. */
    @Test
    fun aChangedAccountGetsAPageOfItsOwn() = history(plays = 1) {
        play(songs(3))
        pass(12.0)
        val before = phone.mirror.deviceIds
        phone.mirror.accountChanged()
        check("the page is still open", !spotify.page.loaded)
        pass(50.0)
        check("no new page", (phone.mirror.deviceIds - before).size == 1 && spotify.uri == player.song?.uri && !spotify.paused)
    }

    /** The song is skipped to and paused before its start has reached the page. */
    @Test
    fun aStartThatArrivesAfterAPauseDoesNotPlayOn() {
        for (step in 1..12) history(plays = 1) {
            play(songs(4))
            pass(50.0)
            repeat(2) { spotify.fates += Fate(reachesMs = 2_500L, repliesMs = 2_600L) }
            player.skip(true)
            pass(1.0)
            player.skip(true)
            pass(step * 0.3)
            player.pause()
            pass(60.0)
            check("the page plays", spotify.paused)
        }
    }

    /** A tap on a line of the lyrics moves a paused song there and plays it. */
    @Test
    fun aPositionMovedInAPauseIsNotTimeThatWasHeard() = (1L..8L).forEach { seed -> positionMovedInAPause(seed) }

    private fun positionMovedInAPause(seed: Long) = history(plays = 1, seed) {
        play(songs(3))
        pass(50.0)
        phone.setOnline(false)
        pass(16.0)
        player.skip(true)
        pass(10.0)
        player.pause()
        pass(90.0)
        player.seek(70_000L)
        player.play()
        pass(5.0)
        player.skip(true)
        pass(5.0)
    }

    /** The first request reached Spotify after the second one, which had started the song. */
    @Test
    fun aStartThatArrivesLateDoesNotMoveSpotishitBack() = history(plays = 2) {
        play(songs(3))
        pass(50.0)
        spotify.fates += Fate(reachesMs = 14_000L, repliesMs = 3_000L, NO_ANSWER)
        spotify.fates += Fate(reachesMs = 300L, repliesMs = 400L)
        player.skip(true)
        pass(60.0)
        check("Spotishit went back", player.position() > 55_000L)
    }

    /** The page went on to the song by itself while the start of it was under way. */
    @Test
    fun aStartOfASongThatThePageIsOnDoesNotMoveSpotishitBack() {
        for (step in 1..12) history(plays = 2) {
            val songs = songs(1, -4_000L..-2_000L) + songs(2)
            play(songs)
            pass(100.0)
            spotify.fates += Fate(reachesMs = 3_000L + step * 300L, repliesMs = 3_100L + step * 300L)
            while (player.song === songs[0]) pass(0.5)
            pass(50.0)
            check("Spotishit went back", player.position() > 45_000L)
        }
    }

    /** With repeat for one song the page begins it again by itself, before the start of the new play arrives. */
    @Test
    fun aStartOfASongThatRepeatsDoesNotMoveSpotishitBack() {
        for (step in 1..12) history(plays = 2) {
            play(songs(3))
            pass(20.0)
            player.setRepeat(ConnectRepeatMode.TRACK)
            pass(30.0)
            spotify.fates += Fate(reachesMs = step * 500L, repliesMs = 100L + step * 500L)
            while (player.ledger.plays.size < 2) pass(0.5)
            pass(50.0)
            check("Spotishit went back", player.position() > 45_000L)
        }
    }

    @Test
    fun resumeInAnotherAppStartsASongWhoseStartWasRefused() {
        for (step in 1..10) history(plays = 2) {
            play(songs(3))
            pass(50.0)
            spotify.fates += Fate(reachesMs = null, repliesMs = 300L, ConnectResult.failure("HTTP 503", retryable = true))
            player.skip(true)
            pass(0.8 + step * 0.3)
            player.pause()
            pass(6.0)
            check("no button", spotify.press("resume"))
            pass(60.0)
            check("another song", player.song?.uri == spotify.uri)
        }
    }

    /** The phone's own device had the account's playback, and the page heard of it only after it took the song up. */
    @Test
    fun thePageGetsItsSongBackAfterAShortTimeOffline() = history(plays = 1) {
        play(songs(3))
        pass(12.0)
        phone.setOnline(false)
        pass(20.0)
        weather.staleActive = 1.0
        phone.setOnline(true)
        pass(4.0)
        weather.staleActive = 0.0
        pass(50.0)
        check("the page does not play", spotify.active == SimSpotify.Device.PAGE && !spotify.paused)
    }

    /**
     * Spotify gives the page of some phones no licence for any song. The page then goes from song to
     * song, about one a second, unless it is stopped; every listen waits until the page can play.
     */
    @Test
    fun aPhoneWithoutLicencesStartsEachSongOnceAndKeepsTheListens() = (1L..10L).forEach { seed ->
        history(plays = 4, seed) {
            spotify.refusals = Int.MAX_VALUE
            play(songs(5))
            pass(60.0)
            repeat(3) {
                player.skip(true)
                pass(60.0)
            }
            // The first two songs are started twice, the others once; each start leads to one song more.
            check("${spotify.ledger.plays.size} songs begun on the page", spotify.ledger.plays.size <= 12)
            player.skip(true)
            pass(5.0)
            check("${phone.queued.map { it.reason }}", phone.queued.size == 4 && phone.queued.all { it.reason == "Spotify didn't play it" })
            spotify.refusals = 0
        }
    }

    @Test
    fun aLicenceRefusedOnceDoesNotCostThePlay() = (1L..10L).forEach { seed ->
        history(plays = 1, seed) {
            spotify.refusals = 1
            play(songs(3))
            pass(60.0)
            check("the page does not play it", spotify.uri == player.song?.uri && !spotify.paused)
            check("kept for later", phone.queued.isEmpty())
        }
    }

    /** Catchup asks less and less often, and gives no play up for a fault of the phone. */
    @Test
    fun nightsWithoutLicencesGiveNoPlayUp() = history(plays = 4) {
        spotify.refusals = Int.MAX_VALUE
        play(songs(5))
        repeat(4) {
            pass(60.0)
            player.skip(true)
        }
        pass(5.0)
        player.pause()
        pass(60.0)
        val before = spotify.ledger.plays.size
        phone.night()
        check("${phone.store.state.pending.map { it.attempts }}", phone.store.state.pending.map { it.attempts } == listOf(0, 0, 0, 0))
        val begun = spotify.ledger.plays.size - before
        check("$begun songs begun in 16 hours", begun in 2..40)
        spotify.refusals = 0
    }

    @Test
    fun quickTapsOnShuffleAndRepeatEndWhereTheListenerLeftThem() {
        for (step in 1..15) history(plays = 1) {
            weather.lateReports = 1.0
            play(songs(6))
            pass(10.0)
            repeat(3) {
                player.setRepeat((player.repeat + 2) % 3)
                pass(step * 0.1)
            }
            repeat(2) {
                player.setShuffle(!player.shuffle)
                pass(step * 0.1)
            }
            pass(50.0)
            check("other settings", player.repeat == ConnectRepeatMode.OFF && !player.shuffle && spotify.repeat == 0 && !spotify.shuffle)
        }
    }

    private companion object {
        val NO_ANSWER = ConnectResult(false, "no answer", retryable = true, unanswered = true)
    }
}
