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
package com.music.spotui.plugin.host.dispatch

import java.io.Closeable

/**
 * Keeps an extension from downloading whole songs while only their openings are wanted.
 *
 * An extension that is offered the rows of a list, or is asked for a stream of which the host
 * copies the opening, prepares the opening and then requests the rest of the song at once, and the
 * listener plays few of these songs. An extension named by [keepsOpenings] keeps the opening when
 * that request fails and repeats the request when the song is played, so the request is refused
 * ([mayFetchRest]) for a song of which only the opening is wanted.
 *
 * The request does not name its song. Just before it, the extension opens a file whose name
 * contains the song's Spotify ID and writes the opening there, so the songs whose files end within
 * the opening are the ones the request can belong to. It is refused only when none of them is
 * wanted whole.
 */
internal class SongOpenings(
    private val clockMs: () -> Long,
    private val keepsOpenings: (pluginId: String) -> Boolean,
    /** The files an extension writes that hold no more than the given number of bytes so far. */
    private val filesUpTo: (pluginId: String, bytes: Long) -> List<String>,
) {
    private enum class Want { WHOLE, READING, OPENING }

    private class Mark(val want: Want, val untilMs: Long)

    private val lock = Object()
    private val marks = HashMap<String, HashMap<String, Mark>>()
    private val downloads = HashMap<String, Int>()

    /** The listener plays [songId] from [pluginId], or will do so next. */
    fun whole(pluginId: String, songId: String?) = mark(pluginId, songId, Want.WHOLE)

    /** [songId] is only prepared for a possible tap. */
    fun opening(pluginId: String, songId: String?) = mark(pluginId, songId, Want.OPENING)

    /** The host copies the opening of [songId] until the result is closed; the rest waits so long. */
    fun reading(pluginId: String, songId: String?): Closeable {
        mark(pluginId, songId, Want.READING)
        return Closeable { mark(pluginId, songId, Want.OPENING) }
    }

    /** Runs [download], during which [pluginId] may request what it wants. */
    suspend fun <T> downloading(pluginId: String, download: suspend () -> T): T {
        synchronized(lock) {
            downloads.merge(pluginId, 1, Int::plus)
            lock.notifyAll()
        }
        try {
            return download()
        } finally {
            synchronized(lock) { downloads.computeIfPresent(pluginId) { _, running -> (running - 1).takeIf { it > 0 } } }
        }
    }

    /**
     * Whether [pluginId] may request a song from byte [from] to its end now. Waits while the host
     * copies the opening of a song the request can belong to, because the extension removes its
     * file when the request fails.
     */
    fun mayFetchRest(pluginId: String, from: Long): Boolean {
        if (!keepsOpenings(pluginId)) return true
        val files = filesUpTo(pluginId, from)
        synchronized(lock) {
            val deadlineMs = clockMs() + LONGEST_READ_MS
            while (true) {
                if (pluginId in downloads) return true
                val now = clockMs()
                val wants = marks[pluginId].orEmpty()
                    .filter { (songId, mark) -> mark.untilMs > now && files.any { songId in it } }
                    .map { it.value.want }
                if (wants.isEmpty() || Want.WHOLE in wants) return true
                if (Want.READING !in wants) return false
                if (now >= deadlineMs) return true
                lock.wait(deadlineMs - now)
            }
        }
    }

    /** Notes what is wanted of [songId]; a song that is wanted whole stays so until its mark ends. */
    private fun mark(pluginId: String, songId: String?, want: Want) {
        if (songId.isNullOrBlank() || !keepsOpenings(pluginId)) return
        synchronized(lock) {
            val now = clockMs()
            val songs = marks.getOrPut(pluginId) { HashMap() }
            songs.values.removeAll { it.untilMs <= now }
            if (want == Want.WHOLE || songs[songId]?.want != Want.WHOLE) songs[songId] = Mark(want, now + MARK_MS)
            lock.notifyAll()
        }
    }

    companion object {
        /** How long after an offer or a lookup the extension may still make its request. */
        internal const val MARK_MS = 60_000L

        /** The longest a request waits for the host to copy an opening; the copy itself takes well under a second. */
        internal const val LONGEST_READ_MS = 5_000L
    }
}
