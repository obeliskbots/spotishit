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
package com.music.spotui.connect.protocol

/**
 * Validation and normalization helpers for `spotify:track:<id>` URIs and 22-character Base62 IDs.
 *
 * What Connect plays is a song or a podcast episode. Both are named by an item id: the plain id of
 * a track, or `episode:<id>` for an episode, which is also the address of its queue entry.
 */
object TrackUri {
    const val TRACK_PREFIX: String = "spotify:track:"
    private const val EPISODE_PREFIX: String = "spotify:episode:"
    private const val EPISODE_ITEM: String = "episode:"
    private const val ID_LENGTH = 22

    /** The item id of a track or episode URI; null for anything else. */
    fun itemId(uri: String?): String? {
        if (uri == null || !uri.startsWith(EPISODE_PREFIX)) return extractTrackId(uri)
        return uri.substring(EPISODE_PREFIX.length).takeIf(::isValidTrackId)?.let { EPISODE_ITEM + it }
    }

    /** The URI of [itemId]; null when it is not an item id. */
    fun itemUri(itemId: String?): String? = when {
        itemId == null -> null
        isEpisode(itemId) -> "spotify:$itemId"
        else -> toTrackUri(itemId)
    }

    /** Whether [itemId] names a podcast episode. */
    fun isEpisode(itemId: String?): Boolean =
        itemId != null && itemId.startsWith(EPISODE_ITEM) && isValidTrackId(itemId.substring(EPISODE_ITEM.length))

    fun extractTrackId(uri: String?): String? {
        if (uri == null || !uri.startsWith(TRACK_PREFIX)) return null
        val id = uri.substring(TRACK_PREFIX.length)
        return if (isValidTrackId(id)) id else null
    }

    fun isValidTrackId(id: String?): Boolean {
        if (id == null || id.length != ID_LENGTH) return false
        for (ch in id) {
            val valid = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9'
            if (!valid) return false
        }
        return true
    }

    fun toTrackUri(trackId: String?): String? =
        if (isValidTrackId(trackId)) "$TRACK_PREFIX$trackId" else null
}
