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

package com.music.spotui.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [NetworkQualityEngine] classification, latency detection, and hysteresis. */
class NetworkQualityEngineTest {

    private val fastOnline = ConnectivitySnapshot(
        hasActiveNetwork = true,
        hasInternet = true,
        validated = true,
        metered = false,
        downstreamKbps = 25_000,
        blocked = false,
    )

    private val offline = ConnectivitySnapshot(
        hasActiveNetwork = false,
        hasInternet = false,
        validated = false,
        metered = false,
        downstreamKbps = 0,
        blocked = false,
    )

    @Test
    fun unvalidatedAndCaptiveNetworksDoNotOfferInternet() {
        assertTrue(offline.offline)
        assertTrue(fastOnline.copy(hasInternet = false).offline)
        assertTrue(fastOnline.copy(blocked = true).offline)
        assertTrue(fastOnline.copy(validated = false).offline)
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline.copy(validated = false), 1_000L)
        engine.evaluate(1_000L)
        assertEquals("no_internet", engine.evaluate(1_800L).reason)
        engine.updateConnectivity(fastOnline.copy(captivePortal = true), 2_000L)
        assertEquals("sign_in", engine.evaluate(2_000L).reason)
    }

    @Test
    fun validatedFastNetworkStaysOnline() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        val eval = engine.evaluate(1_000L)
        assertEquals(NetworkState.ONLINE, eval.state)
        assertFalse(eval.stuckStartActive)
    }

    @Test
    fun blockedNetworkBecomesOfflineAfterHysteresis() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline.copy(blocked = true), 1_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_799L).state)
        val afterDelay = engine.evaluate(1_800L)
        assertEquals(NetworkState.OFFLINE, afterDelay.state)
        assertEquals("blocked", afterDelay.reason)
    }

    @Test
    fun aConnectionHeldBackWhileTheAppWasClosedIsNotShown() {
        val engine = NetworkQualityEngine()
        engine.onScreen(false, 1_000L)
        engine.updateConnectivity(offline, 60_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(60_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(90_000L).state)
        engine.onScreen(true, 100_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(100_100L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(101_900L).state)
        engine.updateConnectivity(fastOnline, 101_950L)
        assertEquals("no message that the connection is back", NetworkState.ONLINE, engine.evaluate(101_950L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(104_000L).state)
    }

    @Test
    fun aConnectionStillMissingAfterTheAppWasOpenedIsShown() {
        val engine = NetworkQualityEngine()
        engine.onScreen(false, 1_000L)
        engine.updateConnectivity(offline, 60_000L)
        engine.evaluate(60_000L)
        engine.onScreen(true, 100_000L)
        assertEquals(1_900L, engine.evaluate(100_100L).retryAfterMs)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(102_000L).state)
        // A loss while the app is open is shown as quickly as ever.
        engine.updateConnectivity(fastOnline, 200_000L)
        engine.evaluate(200_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(201_500L).state)
        engine.updateConnectivity(offline, 300_000L)
        engine.evaluate(300_000L)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(300_800L).state)
    }

    @Test
    fun briefOfflineDropBeforeHysteresisDoesNotFlicker() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(offline, 1_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_000L).state)
        engine.updateConnectivity(fastOnline, 1_500L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_500L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(5_000L).state)
    }

    @Test
    fun validatedReconnectClearsStallsFromThePreviousConnection() {
        val engine = NetworkQualityEngine()
        engine.recordSlowFirstBytes(13_000L, 1_000L)
        assertEquals(NetworkState.LIMITED, engine.evaluate(1_000L).state)
        engine.updateConnectivity(offline, 2_000L)
        engine.evaluate(2_000L)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(2_800L).state)
        engine.updateConnectivity(fastOnline, 3_000L)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(3_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(5_500L).state)
    }

    @Test
    fun validatedLowBandwidthAndMeteredThresholdTriggerLimited() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline.copy(downstreamKbps = 120), 1_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(4_499L).state)
        val limitedUnmetered = engine.evaluate(4_500L)
        assertEquals(NetworkState.LIMITED, limitedUnmetered.state)
        assertEquals("low_bandwidth", limitedUnmetered.reason)

        // Normal cellular estimates (e.g. 350 kbps) do not falsely trigger limited on 4G/5G.
        val healthyMetered = NetworkQualityEngine()
        healthyMetered.updateConnectivity(fastOnline.copy(metered = true, downstreamKbps = 350), 1_000L)
        assertEquals(NetworkState.ONLINE, healthyMetered.evaluate(10_000L).state)

        // Truly degraded cellular bandwidth (< 150 kbps) still triggers limited after dwell.
        val degradedMetered = NetworkQualityEngine()
        degradedMetered.updateConnectivity(fastOnline.copy(metered = true, downstreamKbps = 100), 1_000L)
        assertEquals(NetworkState.ONLINE, degradedMetered.evaluate(1_000L).state)
        assertEquals(NetworkState.ONLINE, degradedMetered.evaluate(4_499L).state)
        assertEquals(NetworkState.LIMITED, degradedMetered.evaluate(4_500L).state)
    }

    @Test
    fun playbackStartStuckOverTenSecondsShowsStuckSongTitleAndRecoversQuickly() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        engine.onPlaybackStartRequested(token = 7L, songTitle = "Midnight City", isLocal = false, nowMs = 1_000L)

        // Normal 4G/5G starts under 10 s stay online.
        assertEquals(NetworkState.ONLINE, engine.evaluate(6_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(10_999L).state)

        val stuck = engine.evaluate(11_000L)
        assertEquals(NetworkState.LIMITED, stuck.state)
        assertTrue(stuck.stuckStartActive)
        assertEquals("Midnight City", stuck.stuckSongTitle)

        // Start succeeds at 11.5 s (under severe threshold) -> stuck label clears and recovers quickly.
        engine.onPlaybackStartEnded(token = 7L, succeeded = true, timedOut = false, nowMs = 12_500L)
        val postStart = engine.evaluate(12_600L)
        assertEquals(NetworkState.LIMITED, postStart.state)
        assertFalse(postStart.stuckStartActive)

        // Recovers once minimum hold + online dwell elapse without waiting 18 seconds.
        assertEquals(NetworkState.ONLINE, engine.evaluate(15_000L).state)
    }

    @Test
    fun localPlaybackStartNeverTriggersSlowConnection() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        engine.onPlaybackStartRequested(token = 9L, songTitle = "Local Track", isLocal = true, nowMs = 1_000L)
        val eval = engine.evaluate(10_000L)
        assertEquals(NetworkState.ONLINE, eval.state)
        assertFalse(eval.stuckStartActive)
    }

    @Test
    fun repeatedTimeoutsTriggerLimitedAndRecoverAfterWindow() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)

        // First two timeouts do not immediately trigger Limited on a healthy network.
        engine.recordTimeout(2_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(2_000L).state)
        engine.recordTimeout(6_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(6_000L).state)

        // Third timeout within window triggers Limited.
        engine.recordTimeout(10_000L)
        val limited = engine.evaluate(10_000L)
        assertEquals(NetworkState.LIMITED, limited.state)
        assertEquals("repeated_timeouts", limited.reason)

        // Minimum hold + recovery dwell keep it stable, then it hides on recovery.
        assertEquals(NetworkState.LIMITED, engine.evaluate(17_900L).state)
        assertEquals(NetworkState.LIMITED, engine.evaluate(18_000L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(19_600L).state)
    }

    @Test
    fun slowFirstBytesTriggerLimitedOnSevereOrRepeatedEvents() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)

        // Normal 4-5 s cellular responses are ignored.
        engine.recordSlowFirstBytes(elapsedMs = 4_500L, nowMs = 1_500L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(1_500L).state)

        // Three slow responses (>= 6 s) within window trigger Limited.
        engine.recordSlowFirstBytes(elapsedMs = 6_500L, nowMs = 2_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(2_000L).state)
        engine.recordSlowFirstBytes(elapsedMs = 6_400L, nowMs = 5_000L)
        assertEquals(NetworkState.ONLINE, engine.evaluate(5_000L).state)
        engine.recordSlowFirstBytes(elapsedMs = 6_300L, nowMs = 8_000L)
        assertEquals(NetworkState.LIMITED, engine.evaluate(8_000L).state)

        // Single severe stall (>= 12 s) triggers Limited immediately.
        val severeEngine = NetworkQualityEngine()
        severeEngine.updateConnectivity(fastOnline, 1_000L)
        severeEngine.recordSlowFirstBytes(elapsedMs = 12_500L, nowMs = 2_000L)
        assertEquals(NetworkState.LIMITED, severeEngine.evaluate(2_000L).state)
    }

    @Test
    fun slowSourcesOnAWorkingConnectionAreNotReportedAsAWeakConnection() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        engine.recordTimeout(2_000L, sourceSide = true)
        engine.recordTimeout(4_000L, sourceSide = true)
        engine.recordTimeout(6_000L, sourceSide = true)
        val sources = engine.evaluate(6_000L)
        assertEquals(NetworkState.LIMITED, sources.state)
        assertTrue(sources.slowSourceOnly)

        // A timeout from the app's own services within the window points at the connection.
        engine.recordTimeout(7_000L)
        assertFalse(engine.evaluate(7_000L).slowSourceOnly)
        // It stops counting once it leaves the window.
        assertTrue(engine.evaluate(7_000L + NetworkQualityEngine.DEFAULT_TIMEOUT_WINDOW_MS + 1L).let {
            it.state != NetworkState.LIMITED || it.slowSourceOnly
        })
    }

    @Test
    fun stuckStartIsASlowSourceUnlessTheLinkIsSlow() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        engine.onPlaybackStartRequested(token = 3L, songTitle = "Never Say Never", isLocal = false, nowMs = 1_000L)
        val stuck = engine.evaluate(11_000L)
        assertEquals(NetworkState.LIMITED, stuck.state)
        assertTrue(stuck.slowSourceOnly)

        engine.updateConnectivity(fastOnline.copy(downstreamKbps = 100), 11_100L)
        val slowLink = engine.evaluate(11_100L)
        assertEquals(NetworkState.LIMITED, slowLink.state)
        assertFalse(slowLink.slowSourceOnly)
    }

    @Test
    fun slowLibraryResponsesCountAsConnectionTrouble() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(fastOnline, 1_000L)
        engine.recordSlowFirstBytes(elapsedMs = 12_500L, nowMs = 2_000L)
        val eval = engine.evaluate(2_000L)
        assertEquals(NetworkState.LIMITED, eval.state)
        assertFalse(eval.slowSourceOnly)
    }

    @Test
    fun interruptedIoExceptionIsNotCountedAsNetworkTimeout() {
        assertFalse(NetworkTimingDataSourceFactory.isTimeoutFailure(java.io.InterruptedIOException("cancelled")))
        assertTrue(NetworkTimingDataSourceFactory.isTimeoutFailure(java.net.SocketTimeoutException("timed out")))
    }

    @Test
    fun offlineMinimumDisplayHoldPreventsRapidFlicker() {
        val engine = NetworkQualityEngine()
        engine.updateConnectivity(offline, 1_000L)
        engine.evaluate(1_000L)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(1_800L).state)

        // Network returns immediately at 2000ms -> stays OFFLINE until minDisplayHoldMs (2500ms).
        engine.updateConnectivity(fastOnline, 2_000L)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(2_000L).state)
        assertEquals(NetworkState.OFFLINE, engine.evaluate(4_200L).state)
        assertEquals(NetworkState.ONLINE, engine.evaluate(4_300L).state)
    }
}
