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

/**
 * The album pages opened in this session, kept in memory so that returning to an album shows its
 * tracks at once instead of searching the catalog and reading the album again.
 *
 * Album pages come from the public catalog and hold nothing of the account, so they are kept
 * across sign-ins. At most [MAX] pages are kept, each for [FRESH_MS].
 */
object AlbumPageCache {
    private const val MAX = 40
    private const val FRESH_MS = 30 * 60 * 1000L

    private val pages = object : LinkedHashMap<String, Pair<Long, AlbumPage>>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, AlbumPage>>?): Boolean = size > MAX
    }

    private fun key(name: String, artist: String) = name.trim().lowercase() + "|" + artist.trim().lowercase()

    /** The page kept for [name] by [artist], or null when none is kept or it is too old. */
    @Synchronized
    fun get(name: String, artist: String, now: Long = System.currentTimeMillis()): AlbumPage? {
        val k = key(name, artist)
        val (at, page) = pages[k] ?: return null
        if (now - at > FRESH_MS) {
            pages.remove(k)
            return null
        }
        return page
    }

    /** Keeps [page] for [name] by [artist]. */
    @Synchronized
    fun put(name: String, artist: String, page: AlbumPage, now: Long = System.currentTimeMillis()) {
        pages[key(name, artist)] = now to page
    }

    /** Forgets every page; for tests. */
    @Synchronized
    internal fun clear() = pages.clear()
}
