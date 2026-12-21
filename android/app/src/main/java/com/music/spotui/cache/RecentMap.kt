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

import java.util.Collections

/**
 * A map that keeps at most [limit] entries. When a new entry would exceed the limit, the least
 * recently used entry is dropped; reading an entry counts as using it.
 *
 * It is meant for memo tables keyed by song, query or text, which otherwise gain one entry for
 * every distinct key seen in a long session. It is not thread-safe: use [threadSafe] when
 * several threads read or write it, and hold the map's lock while iterating over that copy.
 */
class RecentMap<K, V>(private val limit: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {

    init {
        require(limit > 0) { "limit must be positive" }
    }

    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > limit

    companion object {
        /** A thread-safe map that keeps the [limit] most recently used entries. */
        @JvmStatic
        fun <K, V> threadSafe(limit: Int): MutableMap<K, V> = Collections.synchronizedMap(RecentMap<K, V>(limit))
    }
}
