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

/** Connection state of the page-side Spotify bridge. */
enum class SpotifyPluginConnectionState {
    /** The bridge has been disabled for this process. */
    DISABLED,

    /** No page-side bridge is connected. */
    DISCONNECTED,

    /** The extension announced itself and the page bridge is being prepared. */
    CONNECTING,

    /** The page bridge accepts commands and reports playback state. */
    READY,

    /** The last bridge message could not be decoded or reported an error. */
    FAILED,
}
