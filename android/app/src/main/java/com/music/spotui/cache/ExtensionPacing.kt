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
 * Spaces out the requests that caching ahead sends to each extension.
 *
 * Every song cached ahead costs the extension a lookup and a stream request, often several calls
 * to its own server, and many of those servers limit how often a listener may ask. Without
 * spacing, opening a long playlist and scrolling could send dozens of songs to one extension
 * within minutes. Each extension therefore gets:
 *
 * - no limit for the next song, which is about to play;
 * - at least [QUEUE_GAP_MS] between songs cached for the queue;
 * - at least [NEARBY_GAP_MS] between songs on screen or on an opened page;
 * - at least [FAR_GAP_MS] between predicted, library and favourite songs;
 * - and at most [WINDOW_STARTS] songs beyond the queue within [WINDOW_MS].
 *
 * A song that has to wait is skipped for now; a later pass offers it again.
 */
object ExtensionPacing {
    const val QUEUE_GAP_MS = 3_000L
    const val NEARBY_GAP_MS = 10_000L
    const val FAR_GAP_MS = 30_000L
    const val WINDOW_MS = 10L * 60_000L
    const val WINDOW_STARTS = 12

    /** How soon a song is likely to play, which decides its spacing. */
    enum class Urgency { NEXT, QUEUE, NEARBY, FAR }

    private class Record {
        var lastStartMs = Long.MIN_VALUE / 2
        val recent = ArrayDeque<Long>()
    }

    private val records = HashMap<String, Record>()

    /** Monotonic clock in milliseconds; replaced in unit tests. */
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    /**
     * Records a song cached ahead from [providerId] and returns true when it may start now, or
     * returns false (and records nothing) when the extension was asked too recently.
     */
    @Synchronized
    fun tryStart(providerId: String, urgency: Urgency): Boolean {
        val now = clock()
        val record = records.getOrPut(providerId) { Record() }
        while (record.recent.isNotEmpty() && now - record.recent.first() >= WINDOW_MS) record.recent.removeFirst()
        val gap = when (urgency) {
            Urgency.NEXT -> 0L
            Urgency.QUEUE -> QUEUE_GAP_MS
            Urgency.NEARBY -> NEARBY_GAP_MS
            Urgency.FAR -> FAR_GAP_MS
        }
        if (now - record.lastStartMs < gap) return false
        val counted = urgency == Urgency.NEARBY || urgency == Urgency.FAR
        if (counted && record.recent.size >= WINDOW_STARTS) return false
        record.lastStartMs = now
        if (counted) record.recent.addLast(now)
        return true
    }

    /** Forgets every extension's history; used by unit tests. */
    @Synchronized
    internal fun resetForTest() {
        records.clear()
    }
}
