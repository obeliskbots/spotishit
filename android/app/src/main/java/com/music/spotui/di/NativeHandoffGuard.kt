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

/**
 * Decides which side owns playback when playback moves between the native player and the
 * embedded Spotify web player.
 */
object NativeHandoffGuard {

    /**
     * Returns true only when every condition holds: the browser was commanded to be silent,
     * its bridge is connected, the page is ready, the session is authenticated, and the
     * observed page matches the expected context.
     */
    fun canKeepContextDocumentWarm(
        silenceCommanded: Boolean,
        bridgeConnected: Boolean,
        pageReady: Boolean,
        authenticated: Boolean,
        contextMatchesObservedPage: Boolean,
    ): Boolean =
        silenceCommanded && bridgeConnected && pageReady && authenticated && contextMatchesObservedPage

    /**
     * The handoff outcome.
     *
     * [waitForBrowserTeardown] asks the caller to wait until the browser has released audio.
     * [reassertLocalPlayback] asks the caller to restart native playback.
     */
    data class Decision(
        val waitForBrowserTeardown: Boolean,
        val reassertLocalPlayback: Boolean,
    )

    /** Delays (ms) used to reassert native playback after a guarded Spotify web-player handoff. */
    val REASSERT_DELAYS_MS: List<Long> = listOf(250L, 500L)

    /**
     * Returns true when native playback should be reasserted after a Spotify handoff.
     *
     * Only a handoff that actually took over from an active or guarded web-player session
     * triggers reassertion, and any user pause cancels it.
     */
    fun shouldReassertLocalPlayback(
        reassertLocalPlayback: Boolean,
        userPaused: Boolean,
    ): Boolean = reassertLocalPlayback && !userPaused

    /**
     * Computes the handoff outcome.
     *
     * When the browser ended under a guard or silence was commanded, the native player reasserts
     * playback without waiting. Otherwise the caller waits for browser teardown if the native side
     * owns playback or the browser is still producing or reporting audio.
     */
    fun decision(
        browserEndWasGuarded: Boolean,
        ownsPlayback: Boolean,
        browserAudible: Boolean,
        rawBrowserPlaying: Boolean,
        hasActiveMediaSession: Boolean,
        silenceCommanded: Boolean = false,
    ): Decision {
        if (browserEndWasGuarded || silenceCommanded) {
            return Decision(waitForBrowserTeardown = false, reassertLocalPlayback = true)
        }
        val browserActive = ownsPlayback || browserAudible || rawBrowserPlaying || hasActiveMediaSession
        return Decision(waitForBrowserTeardown = browserActive, reassertLocalPlayback = false)
    }
}
