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

package com.music.spotui.data.api

/** Puts recommended songs into an order in which one artist is not heard several times in a row. */
internal object SongVariety {
    /** Fewer recommendations than this are filled up with songs of related artists. */
    const val ENOUGH = 10

    /**
     * [songs] in their order, except that a song waits while the one before it has the same
     * [artist] and another artist is still to come. No song is left out.
     */
    fun <T> spread(songs: List<T>, artist: (T) -> String?): List<T> {
        val waiting = songs.toMutableList()
        val out = ArrayList<T>(songs.size)
        while (waiting.isNotEmpty()) {
            val last = out.lastOrNull()?.let(artist)
            val next = waiting.indexOfFirst { last == null || artist(it) != last }.coerceAtLeast(0)
            out += waiting.removeAt(next)
        }
        return out
    }
}
