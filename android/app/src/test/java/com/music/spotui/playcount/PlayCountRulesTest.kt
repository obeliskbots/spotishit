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
        assertTrue(PlayCountRules.restarted(previousPositionMs = 178_000L, durationMs = 180_000L, positionMs = 500L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 60_000L, durationMs = 180_000L, positionMs = 500L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 178_000L, durationMs = 180_000L, positionMs = 179_000L))
        assertFalse(PlayCountRules.restarted(previousPositionMs = 178_000L, durationMs = 0L, positionMs = 0L))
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
}
