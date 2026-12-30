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

package com.music.spotui.auto

import androidx.media3.common.MediaItem
import java.util.concurrent.ConcurrentHashMap

/**
 * The results of the latest search of each car browser. A browser reads them in pages, and its next
 * search is answered anew, also for the same words: the first answer may have come without a
 * connection or before the library changed.
 */
class CarSearches {
    private class Found(val query: String, val items: List<MediaItem>, @Volatile var shown: Boolean)

    private val found = ConcurrentHashMap<String, Found>()

    /** Keeps the [items] found for [query] until [browser] asks for them. */
    fun found(browser: String, query: String, items: List<MediaItem>) {
        found[browser] = Found(query, items, shown = false)
    }

    /** Keeps the [items] whose first page [browser] is given now, for its later pages. */
    fun shown(browser: String, query: String, items: List<MediaItem>) {
        found[browser] = Found(query, items, shown = true)
    }

    /** The results from which [page] of [query] is taken, or null when [browser] needs a new search. */
    fun page(browser: String, query: String, page: Int): List<MediaItem>? {
        val held = found[browser]?.takeIf { it.query == query } ?: return null
        if (page <= 0) {
            synchronized(held) {
                if (held.shown) return null
                held.shown = true
            }
        }
        return held.items
    }

    fun remove(browser: String) {
        found.remove(browser)
    }

    fun clear() = found.clear()
}
