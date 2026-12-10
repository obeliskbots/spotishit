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

/** A host that can show the managed Spotify tabs and send bridge commands. */
interface SpotUiBrowserHost {
    /** Connection state of the page-side Spotify bridge. */
    val pluginConnection: StateFlow<SpotifyPluginConnectionState>

    /** Ensures the managed Spotify tab exists and returns whether it is shown. */
    fun ensureManagedSpotifyTab(): Boolean

    /** Selects the page that the managed tab opens. */
    fun setManagedTabPurpose(purpose: ManagedTabPurpose)

    /** Shows the managed browser at the Spotify tab. */
    fun showBrowserAtSpotify(): Boolean

    /** Shows the native Spotishit surface. */
    fun showSpotUi(): Boolean

    /** Sends a transport command to the page bridge. */
    fun sendPluginCommand(command: SpotifyPluginCommand): Boolean
}
