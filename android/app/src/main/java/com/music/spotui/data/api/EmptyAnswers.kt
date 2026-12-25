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

import android.os.SystemClock

/**
 * Decides when an empty answer replaces a stored list that has entries.
 *
 * A server in trouble can answer with an empty list and no error. The stored list stays then, and
 * the answer counts once a later one, at least [APART_MS] after it, is empty as well. A list that
 * the listener empties in the app is stored empty at once and needs no such answer.
 */
internal object EmptyAnswers {
    /** How far apart the two answers are at least. */
    const val APART_MS = 5 * 60_000L

    /** When each list was first answered as empty, by its key. */
    private val since = HashMap<String, Long>()

    /**
     * Whether an answer for the list [key] can be stored: [empty] tells that the answer has no
     * entries, and [stored] that the copy on the phone has some.
     */
    @Synchronized
    fun believed(key: String, empty: Boolean, stored: Boolean): Boolean {
        if (!empty || !stored) {
            since -= key
            return true
        }
        val now = SystemClock.elapsedRealtime()
        return now - since.getOrPut(key) { now } >= APART_MS
    }
}
