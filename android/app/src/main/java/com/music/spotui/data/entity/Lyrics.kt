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

package com.music.spotui.data.entity

/** One timestamped line of synced lyrics. [timeMs] is the start time in ms. */
data class LyricLine(
    val timeMs: Long,
    val text: String,
)

/**
 * Lyrics for a track. When [synced] is true, [lines] carry real timestamps and the UI
 * highlights and scrolls them in time with playback. Otherwise [lines] are the plain lyric
 * lines (timeMs = 0) shown statically.
 */
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
) {
    val isEmpty: Boolean get() = lines.isEmpty()
}
