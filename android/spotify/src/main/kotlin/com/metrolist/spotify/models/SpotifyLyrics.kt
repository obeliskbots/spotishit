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

package com.metrolist.spotify.models

/**
 * Synced lyrics from Spotify's own color-lyrics endpoint (what the official
 * client shows). `synced` is true for LINE_SYNCED responses; unsynced lyrics
 * come back with all `startMs` = 0.
 */
data class SpotifyLyrics(
    val synced: Boolean,
    val lines: List<SpotifyLyricLine>,
)

data class SpotifyLyricLine(
    val startMs: Long,
    val words: String,
)
