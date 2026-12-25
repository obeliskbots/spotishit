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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayCountRulesTest {
    @Test
    fun onlyARefusedSongLicenceCountsAsOne() {
        val licence = "https://gew4-spclient.spotify.com/widevine-license/v1/audio/license"
        assertTrue(PlayCountRules.licenceRefused(licence, 403))
        assertTrue(PlayCountRules.licenceRefused("$licence?x=1", 403))
        assertFalse("a busy server is not a refusal", PlayCountRules.licenceRefused(licence, 503))
        assertFalse(PlayCountRules.licenceRefused("https://gew4-spclient.spotify.com/widevine-license/v1/application-certificate", 403))
        assertFalse("an address the page declines itself", PlayCountRules.licenceRefused("https://www.gstatic.com/x.js", 403))
    }

    private fun reason(
        enabled: Boolean = true,
        signedIn: Boolean = true,
        trackId: String? = "3tbNLG96G6GNbNVhWJWjqR",
        provider: String = "Lossless",
        speed: Float = 1f,
        online: Boolean = true,
        dataSaver: Boolean = false,
        supported: Boolean = true,
    ) = PlayCountRules.skipReason(enabled, signedIn, trackId, provider, speed, online, dataSaver, supported)

    @Test
    fun anySourceOfASpotifyTrackIsCounted() {
        assertNull(reason())
        assertNull(reason(provider = "Downloaded"))
        assertNull(reason(provider = "YouTube"))
        assertNull(reason(provider = "Direct"))
    }

    @Test
    fun songsThatCannotOrShouldNotBeMirrored() {
        assertEquals("setting off", reason(enabled = false))
        assertEquals("not signed in to Spotify", reason(signedIn = false))
        assertEquals("no Spotify track", reason(trackId = null))
        assertEquals("already played by the Spotify web player", reason(provider = "Spotify web"))
        // The page follows speeds from 0.5x to 2x; only speeds outside that range keep it idle.
        assertEquals(null, reason(speed = 1.25f))
        assertEquals(null, reason(speed = 0.5f))
        assertEquals(null, reason(speed = 2f))
        assertTrue(reason(speed = 2.5f)!!.startsWith("playback speed"))
        assertTrue(reason(speed = 0.25f)!!.startsWith("playback speed"))
        assertEquals("offline", reason(online = false))
        assertEquals("Data Saver is on", reason(dataSaver = true))
        assertEquals("this WebView cannot host the page", reason(supported = false))
    }

    @Test
    fun restartIsANewPlay() {
        assertTrue(PlayCountRules.restarted(previousPositionMs = 178_000L, endMs = 180_000L, positionMs = 500L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 60_000L, endMs = 180_000L, positionMs = 500L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 178_000L, endMs = 180_000L, positionMs = 179_000L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 178_000L, endMs = 0L, positionMs = 0L))
        // The last sample was five seconds before the end.
        assertTrue(PlayCountRules.restarted(previousPositionMs = 174_000L, endMs = 180_000L, positionMs = 600L, playedMs = 5_000L))
    }

    /** A crossfade or a skip leaves the first of two rows with the same song before its end. */
    @Test
    fun theSameSongInTheNextRowIsANewPlay() {
        assertTrue(PlayCountRules.restarted(previousPositionMs = 60_000L, endMs = 180_000L, positionMs = 500L, nextRow = true))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 400L, endMs = 180_000L, positionMs = 500L, nextRow = true))
    }

    @Test
    fun alignmentNeedsDriftAndSpacing() {
        assertTrue(PlayCountRules.shouldAlign(pageMs = 50_000L, localMs = 40_000L, sinceLastAlignMs = 60_000L))
        assertFalse(PlayCountRules.shouldAlign(pageMs = 41_000L, localMs = 40_000L, sinceLastAlignMs = 60_000L))
        assertFalse(PlayCountRules.shouldAlign(pageMs = 50_000L, localMs = 40_000L, sinceLastAlignMs = 2_000L))
    }

    @Test
    fun pageThatPlaysOnByItselfIsPaused() {
        val want = "spotify:track:3tbNLG96G6GNbNVhWJWjqR"
        val other = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
        assertTrue(PlayCountRules.wentOnByItself(other, want, ad = false, paused = false, inGrace = false))
        assertFalse("same track", PlayCountRules.wentOnByItself(want, want, ad = false, paused = false, inGrace = false))
        assertFalse("an ad", PlayCountRules.wentOnByItself(other, want, ad = true, paused = false, inGrace = false))
        assertFalse("already paused", PlayCountRules.wentOnByItself(other, want, ad = false, paused = true, inGrace = false))
        assertFalse("a command from another device", PlayCountRules.wentOnByItself(other, want, ad = false, paused = false, inGrace = true))
        assertFalse("an episode", PlayCountRules.wentOnByItself("spotify:episode:x", want, ad = false, paused = false, inGrace = false))
    }

    /** Shuffled lists and single songs end in a song of Spotify's choice, which nobody listened to. */
    @Test
    fun thePageStopsBeforeItsSongEndsUnlessItGoesOnToSpotishitsNextSong() {
        val next = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
        assertFalse(PlayCountRules.stopsAtEnd(pageNext = next, localNext = next, repeatsSong = false))
        assertTrue("Spotify's choice", PlayCountRules.stopsAtEnd(pageNext = null, localNext = next, repeatsSong = false))
        assertTrue("the queue changed", PlayCountRules.stopsAtEnd(pageNext = "spotify:track:a", localNext = next, repeatsSong = false))
        assertTrue("the last song", PlayCountRules.stopsAtEnd(pageNext = null, localNext = null, repeatsSong = false))
        assertFalse("repeat one", PlayCountRules.stopsAtEnd(pageNext = null, localNext = next, repeatsSong = true))
    }

    @Test
    fun theStopFollowsThePagesSpeed() {
        assertEquals(98_800L, PlayCountRules.untilStop(positionMs = 80_000L, durationMs = 180_000L, rate = 1f))
        assertEquals(49_400L, PlayCountRules.untilStop(positionMs = 80_000L, durationMs = 180_000L, rate = 2f))
        assertEquals(0L, PlayCountRules.untilStop(positionMs = 179_500L, durationMs = 180_000L, rate = 1f))
    }

    @Test
    fun thePagePlaysOnWhenSpotishitWentBack() {
        assertTrue(PlayCountRules.playsOnAfterStop(localMs = 60_000L, durationMs = 180_000L))
        assertFalse(PlayCountRules.playsOnAfterStop(localMs = 176_000L, durationMs = 180_000L))
        assertFalse("a longer version", PlayCountRules.playsOnAfterStop(localMs = 195_000L, durationMs = 180_000L))
    }

    @Test
    fun anotherSongIsPausedBeforeAStart() {
        val want = "spotify:track:3tbNLG96G6GNbNVhWJWjqR"
        val left = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
        val stray = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        fun stops(page: String?, first: Boolean, paused: Boolean = false, ad: Boolean = false) =
            PlayCountRules.stopsBeforeStart(page, want, left, ad = ad, paused = paused, first = first)
        assertFalse("the song just left gives way to the start", stops(left, first = true))
        assertTrue("the start did not come", stops(left, first = false))
        assertTrue("nobody asked for it", stops(stray, first = true))
        assertFalse(stops(want, first = false))
        assertFalse(stops(stray, first = false, paused = true))
        assertFalse("an advertisement item", stops(stray, first = false, ad = true))
        assertFalse(stops(null, first = false))
    }

    @Test
    fun startWaitsForAnAdvertisementItem() {
        assertTrue(PlayCountRules.waitForAd(adShowing = true, adSince = 1_000L, now = 10_000L))
        assertFalse("no advertisement", PlayCountRules.waitForAd(adShowing = false, adSince = 1_000L, now = 10_000L))
        assertFalse("start unknown", PlayCountRules.waitForAd(adShowing = true, adSince = 0L, now = 10_000L))
        assertFalse(
            "waited long enough",
            PlayCountRules.waitForAd(adShowing = true, adSince = 1_000L, now = 1_000L + PlayCountRules.AD_WAIT_MS),
        )
    }

    @Test
    fun aPausedAdvertisementItemIsResumedAtMostEveryFewSeconds() {
        assertTrue("never resumed", PlayCountRules.resumeAd(now = 5_000L, lastResumedAt = 0L))
        assertFalse("just resumed", PlayCountRules.resumeAd(now = 6_000L, lastResumedAt = 5_000L))
        assertTrue(
            "gap over",
            PlayCountRules.resumeAd(now = 5_000L + PlayCountRules.AD_RESUME_GAP_MS, lastResumedAt = 5_000L),
        )
    }

    /** The page's controls act on the active device, so they stay unused while a desktop plays. */
    @Test
    fun thePageIsNotControlledWhileAnotherDevicePlays() {
        assertTrue(PlayCountRules.mayControl(pageActive = true, playsElsewhere = false))
        assertTrue(PlayCountRules.mayControl(pageActive = null, playsElsewhere = false))
        assertFalse(PlayCountRules.mayControl(pageActive = false, playsElsewhere = false))
        assertFalse("the page has not heard of it yet", PlayCountRules.mayControl(pageActive = true, playsElsewhere = true))
    }
}
