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
 * Returns the length the native player reports for the request it is playing, or 0 when the
 * request, the identity token and the media ID do not all belong to the same playback. Used only
 * to fill a song whose Spotify duration is unknown.
 */
internal fun playbackDurationForRequest(current: String, query: String, token: String, mediaId: String?, duration: Long): Int =
    if (current.isNotBlank() && current == query && token == mediaId && duration in 1..Int.MAX_VALUE.toLong()) duration.toInt() else 0
