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

import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.data.entity.ArtistOverviewModel

/**
 * Pages of the catalog opened in this session, by key, kept in memory so that a page opened again
 * stands at once instead of being read again. The pages come from the public catalog and hold
 * nothing of the account, so they are kept across sign-ins. At most [max] pages are kept, each for
 * [FRESH_MS].
 */
internal class PageCache<T : Any>(private val max: Int) {
    private val pages = object : LinkedHashMap<String, Pair<Long, T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, T>>?): Boolean = size > max
    }

    /** The page kept as [key], or null when none is kept or it is too old. */
    @Synchronized
    fun get(key: String, now: Long): T? {
        val (at, page) = pages[key] ?: return null
        if (now - at <= FRESH_MS) return page
        pages.remove(key)
        return null
    }

    /** Keeps [page] as [key]. */
    @Synchronized
    fun put(key: String, page: T, now: Long) {
        pages[key] = now to page
    }

    /** Forgets every page; for tests. */
    @Synchronized
    fun clear() = pages.clear()

    private companion object {
        const val FRESH_MS = 30 * 60 * 1000L
    }
}

/** The album pages opened in this session, by name and artist. */
object AlbumPageCache {
    private val pages = PageCache<AlbumPage>(40)

    private fun key(name: String, artist: String) = name.trim().lowercase() + "|" + artist.trim().lowercase()

    private const val SONG = "spotify:track:"

    /** What stands in for the id of an album of which only the song [trackId] is known; empty without one. */
    @JvmStatic
    fun ofSong(trackId: String?): String = if (trackId.isNullOrBlank()) "" else SONG + trackId

    /** The song that [id] names instead of an album, or null. */
    fun songOf(id: String): String? = if (id.startsWith(SONG)) id.removePrefix(SONG) else null

    /**
     * The page kept for [name] by [artist], or null when none is kept or it is too old. Several
     * releases can share a name, so with an [id] only the page of that release is returned, and
     * with a song ([ofSong]) only the page opened from it or one that holds it.
     */
    fun get(name: String, artist: String, id: String = "", now: Long = System.currentTimeMillis()): AlbumPage? {
        val page = pages.get(key(name, artist), now)
        val song = songOf(id) ?: return page?.takeIf { id.isBlank() || it.details.id == id }
        return page?.takeIf { held -> held.songs.any { it.spotifyTrackId == song } } ?: pages.get(id, now)
    }

    /** Keeps [page] for [name] by [artist], and for the song named by [id] when it was opened from one. */
    fun put(name: String, artist: String, page: AlbumPage, id: String = "", now: Long = System.currentTimeMillis()) {
        pages.put(key(name, artist), page, now)
        if (songOf(id) != null) pages.put(id, page, now)
    }

    /** Forgets every page; for tests. */
    internal fun clear() = pages.clear()
}

/**
 * The artist pages opened in this session with their whole discography, by artist id. Fewer are
 * kept than of albums, because a discography can name several hundred releases.
 */
object ArtistPageCache {
    private val pages = PageCache<ArtistOverviewModel>(12)

    /** The page kept for the artist [id], or null when none is kept or it is too old. */
    fun get(id: String, now: Long = System.currentTimeMillis()): ArtistOverviewModel? = pages.get(id, now)

    /** Keeps [page], unless its discography is missing or still being read. */
    fun put(page: ArtistOverviewModel, now: Long = System.currentTimeMillis()) {
        if (page.id.isNotBlank() && !page.discographyPending && page.discography.isNotEmpty()) pages.put(page.id, page, now)
    }

    /** Forgets every page; for tests. */
    internal fun clear() = pages.clear()
}
