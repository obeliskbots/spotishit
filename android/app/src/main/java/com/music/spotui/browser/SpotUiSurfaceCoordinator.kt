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

package com.music.spotui.browser

import kotlinx.coroutines.flow.StateFlow

/** Coordinates switching between the native and browser surfaces. */
object SpotUiSurfaceCoordinator {
    private val stateMachine = SpotUiSurfaceStateMachine()

    /** The current surface, updated after a successful switch. */
    val surface: StateFlow<SpotUiSurface> = stateMachine.surface

    /** Shows the native Spotishit surface when a browser host is attached. */
    @JvmStatic
    fun showSpotUi(): Boolean {
        val host = SpotUiFeature.browserHost() ?: return false
        return stateMachine.showSpotUi(host)
    }

    /** Shows the managed browser at Spotify when a browser host is attached. */
    @JvmStatic
    fun showBrowserAtSpotify(): Boolean {
        val host = SpotUiFeature.browserHost() ?: return false
        return stateMachine.showBrowserAtSpotify(host)
    }
}
