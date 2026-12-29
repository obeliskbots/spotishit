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

package com.metrolist.spotify

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A file of the listener's own that a playlist lists. The catalog has no entry for it: all that is
 * known of it is in its address, `spotify:local:<artist>:<album>:<title>:<seconds>`, with each part
 * encoded as in a web form. Artist and album are empty when the file carries no such tags.
 */
data class SpotifyLocalFile(
    val artist: String,
    val album: String,
    val title: String,
    val durationMs: Int,
) {
    /** The address of this file, which [of] reads. It names the length in whole seconds. */
    val address: String
        get() = PREFIX + listOf(artist, album, title, (durationMs / 1000).toString()).joinToString(":") { URLEncoder.encode(it, "UTF-8") }

    companion object {
        private const val PREFIX = "spotify:local:"

        /** Whether [uri] is the address of a local file. */
        @JvmStatic
        fun isAddress(uri: String?): Boolean = uri != null && uri.startsWith(PREFIX, ignoreCase = true)

        /** What the address [uri] says about its file, or null for any other address. */
        fun of(uri: String?): SpotifyLocalFile? {
            if (uri == null || !isAddress(uri)) return null
            val parts = uri.substring(PREFIX.length).split(':').map(::decode)
            fun part(index: Int) = parts.getOrNull(index).orEmpty().trim()
            val seconds = part(3).toLongOrNull() ?: 0L
            val duration = seconds.coerceIn(0L, Int.MAX_VALUE.toLong()).times(1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            return SpotifyLocalFile(part(0), part(1), part(2), duration)
        }

        private fun decode(part: String): String = runCatching { URLDecoder.decode(part, "UTF-8") }.getOrDefault(part)
    }
}
