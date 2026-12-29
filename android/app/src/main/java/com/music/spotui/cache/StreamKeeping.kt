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
package com.music.spotui.cache

import android.os.SystemClock

/**
 * Remembers which extensions give streams that can be cached before a song is played.
 *
 * Some extensions answer with a one-way pipe, others with a playlist of many files. Neither can
 * be cached ahead: asking for one looks the song up, starts its download and throws it away. An
 * extension that answered [PIPES_IN_A_ROW] different songs with a pipe is therefore not asked
 * ahead any more, and a song that came as a pipe or a playlist is not asked for again. Both last
 * until the app starts again or the extension changes its version. A song that an extension could not serve
 * is left alone for [FAILED_REST_MS], because the same page asks for its songs at every opening.
 * A tapped song is always asked for.
 */
object StreamKeeping {
    /** Different songs an extension answers with a pipe before it is no longer asked ahead. */
    const val PIPES_IN_A_ROW = 2
    private const val MAX_SONGS = 512

    /** How long a song is not asked ahead again from an extension that could not serve it. */
    const val FAILED_REST_MS = 30L * 60_000L

    private val pipedSongs = HashMap<String, MutableSet<String>>()
    private val playlistSongs = RecentMap<String, Boolean>(MAX_SONGS)
    private val failedSongs = RecentMap<String, Long>(MAX_SONGS)

    /** Whether [extension] can be asked for [trackId] ahead of time. */
    @Synchronized
    fun worthAsking(extension: String, trackId: String): Boolean {
        val piped = pipedSongs[extension].orEmpty()
        return piped.size < PIPES_IN_A_ROW && trackId !in piped && playlistSongs["$extension|$trackId"] == null &&
            !failedLately(extension, trackId)
    }

    /** [extension] answered with a stream that could be cached. */
    @Synchronized
    fun kept(extension: String) {
        pipedSongs.remove(extension)
    }

    /** [extension] answered [trackId] with a one-way [pipe], or with a playlist of many files. */
    @Synchronized
    fun notKept(extension: String, trackId: String, pipe: Boolean) {
        if (pipe) pipedSongs.getOrPut(extension) { HashSet() } += trackId else playlistSongs["$extension|$trackId"] = true
    }

    /** [extension] could not serve [trackId], or its server did not answer. */
    @Synchronized
    fun failed(extension: String, trackId: String) {
        failedSongs["$extension|$trackId"] = SystemClock.elapsedRealtime()
    }

    /** Whether [extension] could not serve [trackId] a short time ago. */
    @Synchronized
    fun failedLately(extension: String, trackId: String): Boolean {
        val at = failedSongs["$extension|$trackId"] ?: return false
        return SystemClock.elapsedRealtime() - at < FAILED_REST_MS
    }

    /** Forgets every answer; used by unit tests. */
    @Synchronized
    internal fun resetForTest() {
        pipedSongs.clear()
        playlistSongs.clear()
        failedSongs.clear()
    }
}
