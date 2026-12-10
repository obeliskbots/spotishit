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

import com.music.spotui.extensions.ExtensionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for mapping connectivity states to top-bar labels and severity tones. */
class NetworkNoticeBannerTest {

    @Test
    fun playbackLimitDistinguishesAutomaticRetryFromSwitchingSourceAndManualRetry() {
        assertEquals(
            NetworkNoticeSpec("Direct limit · Retrying in {}", NetworkNoticeTone.PLAYBACK_LIMITED, "2 min"),
            ExtensionEvent.DirectRateLimited(retryAfterSeconds = 61, waitingToRetry = true).noticeSpec(),
        )
        assertEquals(
            NetworkNoticeSpec("Direct limit · Switching source", NetworkNoticeTone.PLAYBACK_LIMITED),
            ExtensionEvent.DirectRateLimited(retryAfterSeconds = 61, fellBackToAnotherSource = true).noticeSpec(),
        )
        assertEquals(
            NetworkNoticeSpec("Direct limit · Try again in {}", NetworkNoticeTone.PLAYBACK_LIMITED, "12 s"),
            ExtensionEvent.DirectRateLimited(retryAfterSeconds = 12).noticeSpec(),
        )
        assertEquals(
            NetworkNoticeSpec("Direct playback temporarily limited", NetworkNoticeTone.PLAYBACK_LIMITED),
            ExtensionEvent.DirectRateLimited().noticeSpec(),
        )
    }

    @Test
    fun onlineStateHidesTopBar() {
        assertNull(resolveNetworkNoticeSpec(NetworkBannerState(state = NetworkState.ONLINE, offline = false)))
    }

    @Test
    fun limitedStateShowsShittyConnectionWithShittyTone() {
        val spec = resolveNetworkNoticeSpec(
            NetworkBannerState(state = NetworkState.LIMITED, reason = "slow", offline = false),
        )
        assertEquals(NetworkNoticeSpec("Shitty connection", NetworkNoticeTone.SHITTY), spec)
    }

    @Test
    fun offlineReasonsMapToExpectedTitlesAndTones() {
        assertEquals(
            NetworkNoticeSpec("Wi-Fi sign-in needed", NetworkNoticeTone.SIGN_IN),
            resolveNetworkNoticeSpec(NetworkBannerState(state = NetworkState.OFFLINE, reason = "sign_in", offline = true)),
        )
        assertEquals(
            NetworkNoticeSpec("Connected without internet", NetworkNoticeTone.OFFLINE),
            resolveNetworkNoticeSpec(NetworkBannerState(state = NetworkState.OFFLINE, reason = "no_internet", offline = true)),
        )
        assertEquals(
            NetworkNoticeSpec("Internet access restricted", NetworkNoticeTone.OFFLINE),
            resolveNetworkNoticeSpec(NetworkBannerState(state = NetworkState.OFFLINE, reason = "blocked", offline = true)),
        )
        assertEquals(
            NetworkNoticeSpec("You're offline", NetworkNoticeTone.OFFLINE),
            resolveNetworkNoticeSpec(NetworkBannerState(state = NetworkState.OFFLINE, reason = "no_active_network", offline = true)),
        )
    }

    @Test
    fun recoveringFromOfflineShowsBackOnline() {
        val spec = resolveNetworkNoticeSpec(
            NetworkBannerState(state = NetworkState.OFFLINE, reason = "no_active_network", offline = false),
        )
        assertEquals(NetworkNoticeSpec("Back online", NetworkNoticeTone.RECOVERED), spec)
    }
}
