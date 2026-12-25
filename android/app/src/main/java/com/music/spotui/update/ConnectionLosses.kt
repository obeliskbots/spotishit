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

/**
 * Tells a connection that was really lost from one that Android holds back while the app is closed.
 *
 * Android blocks the network of an app that has been in the background for a while and gives it back
 * when the app is opened again. The phone was online all the time, so the open page has nothing to
 * load again.
 */
internal class ConnectionLosses {
    /** Whether Android holds the connection back since the app was closed. */
    private var heldBack = false

    /** Whether the connection is lost, and not only held back. */
    var lost = false
        private set

    /** How often a lost connection came back. */
    var returns = 0
        private set

    /**
     * Takes in the connection as the app sees it now. [blocked] is true while Android blocks the
     * app's requests, and [shown] once the listener was told that there is no connection.
     */
    @Synchronized
    fun update(offline: Boolean, blocked: Boolean, onScreen: Boolean, shown: Boolean) {
        heldBack = offline && !shown && (heldBack || blocked && !onScreen)
        val now = offline && !heldBack
        if (lost && !now) returns++
        lost = now
    }
}
