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
package com.music.spotui.orpheon

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor

/**
 * Shapes a Spotishit track as the object an Orpheon hook receives.
 *
 * The field names and the quality words are the ones the Orpheon extension API documents:
 * `id`, `uri`, `title`, `artist`, `artists`, `album`, `durationMs`, `isrc`, `cover`, `quality`
 * and, for audio sources, `ahead`.
 */
object OrpheonTracks {

    /** Maps [track] to the hook input for [quality] and speculative [ahead] flag. */
    fun map(track: TrackDescriptor, quality: String, ahead: Boolean = false): Map<String, Any?> = linkedMapOf(
        "id" to (track.spotifyTrackId ?: track.spotishitTrackId),
        "uri" to (track.uri ?: track.spotifyTrackId?.let { "spotify:track:$it" }),
        "title" to track.title,
        "artist" to (track.artists.firstOrNull() ?: ""),
        "artists" to track.artists,
        "album" to (track.album ?: ""),
        "durationMs" to track.durationMs,
        "isrc" to track.isrc,
        "cover" to null,
        "quality" to quality,
        "ahead" to ahead,
    )

    /** Maps a Spotishit quality tier to the Orpheon quality word. */
    fun quality(tier: String): String = when (tier.lowercase()) {
        PluginContract.Quality.HIRES, PluginContract.Quality.ATMOS -> "hi-res"
        PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIGH -> "cd"
        else -> "small"
    }
}
