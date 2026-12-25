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

import java.util.TreeSet

/**
 * Which network fetches of each track list (Liked Songs, playlists) run, by list key. Several can
 * run at the same time; a ticket says which of them is the newest, and only that one may change
 * the list. [HomeCache] owns the tickets and calls every member under its account lock.
 */
internal class ListTickets {
    private val running = HashMap<String, TreeSet<Long>>()

    /** The newest fetch of each list that saved a complete list. */
    private val completed = HashMap<String, Long>()

    /**
     * The newest fetch started for each of the [STARTS_KEPT] lists fetched most recently. A list
     * that dropped out counts as started at [forgottenStart], the newest ticket among the dropped
     * entries, so a probe never takes it for quiet when a fetch may have started after the probe
     * began (see [isQuietSince]).
     */
    private val started = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean {
            if (size <= STARTS_KEPT) return false
            forgottenStart = maxOf(forgottenStart, eldest.value)
            return true
        }
    }
    private var forgottenStart = 0L

    /** The ticket most recently handed out. */
    var newest = 0L
        private set

    /** How many lists the start record holds. */
    val startsHeld: Int get() = started.size

    /** Registers a new fetch of [listKey] and returns its ticket. */
    fun start(listKey: String): Long {
        val ticket = ++newest
        running.getOrPut(listKey) { TreeSet() }.add(ticket)
        started.remove(listKey)
        started[listKey] = ticket
        return ticket
    }

    /** Returns [ticket] once its fetch has ended, successfully or not. */
    fun finish(listKey: String, ticket: Long) {
        val tickets = running[listKey] ?: return
        tickets.remove(ticket)
        if (tickets.isEmpty()) {
            running.remove(listKey)
            // Every later fetch gets a larger ticket, so the completed mark is needed only while
            // fetches of the list run.
            completed.remove(listKey)
        }
    }

    /**
     * True while [ticket] is the newest running fetch of [listKey] and no newer fetch saved a
     * complete list. When a newer fetch fails or is cancelled, the newest older fetch that is
     * still running becomes the newest again and may still save its list.
     */
    fun isLatest(listKey: String, ticket: Long): Boolean {
        val tickets = running[listKey]
        if (tickets.isNullOrEmpty() || tickets.last() != ticket) return false
        return isNewerThanCompleted(listKey, ticket)
    }

    /** Whether no fetch of [listKey] that started after [ticket], or [ticket] itself, saved a complete list. */
    fun isNewerThanCompleted(listKey: String, ticket: Long): Boolean = ticket > (completed[listKey] ?: 0L)

    /** Records that the fetch [ticket] saved a complete list. */
    fun markCompleted(listKey: String, ticket: Long) {
        completed[listKey] = ticket
    }

    /** Whether [ticket] is the newest fetch of [listKey] that saved a complete list. */
    fun isNewestCompleted(listKey: String, ticket: Long): Boolean = completed[listKey] == ticket

    /** Whether no fetch of [listKey] runs and none started after the ticket [seen] was handed out. */
    fun isQuietSince(listKey: String, seen: Long): Boolean =
        running[listKey].isNullOrEmpty() && (started[listKey] ?: forgottenStart) <= seen

    /** Ends every fetch: none of their tickets is the newest any more. */
    fun clear() {
        running.clear()
        completed.clear()
        started.clear()
    }

    private companion object {
        const val STARTS_KEPT = 64
    }
}
