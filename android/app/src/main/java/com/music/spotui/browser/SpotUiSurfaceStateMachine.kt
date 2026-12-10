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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks which surface is visible and asks the host to switch it. */
internal class SpotUiSurfaceStateMachine(
    initialSurface: SpotUiSurface = SpotUiSurface.SPOTUI,
) {
    private val mutableSurface = MutableStateFlow(initialSurface)

    /** The current surface. */
    val surface: StateFlow<SpotUiSurface> = mutableSurface.asStateFlow()

    /** Shows the native surface when the host accepts the switch. */
    fun showSpotUi(host: SpotUiBrowserHost): Boolean {
        if (!host.showSpotUi()) {
            return false
        }
        mutableSurface.value = SpotUiSurface.SPOTUI
        return true
    }

    /** Shows the browser at Spotify when the host accepts the switch. */
    fun showBrowserAtSpotify(host: SpotUiBrowserHost): Boolean {
        if (!host.showBrowserAtSpotify()) {
            return false
        }
        mutableSurface.value = SpotUiSurface.BRAVE
        return true
    }
}
