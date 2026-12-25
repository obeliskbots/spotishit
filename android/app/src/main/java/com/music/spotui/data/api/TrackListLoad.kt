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

import com.music.spotui.data.entity.SongsModel

/**
 * One load of [list] over the network for [account]. Several loads of a list can run at the same
 * time; only the newest running one changes the list, so an older answer never replaces a newer
 * one. Every load must be ended with [finish], whatever its outcome.
 */
internal class TrackListLoad(private val account: AccountRequest, private val list: StoredTrackList) {
    private val ticket = HomeCache.startListFetch(list.fetchKey)

    /** The length of the incomplete list this load saved last, or 0. */
    var savedRows = 0
        private set

    fun finish() = HomeCache.finishListFetch(list.fetchKey, ticket)

    fun isNewest(): Boolean = HomeCache.isLatestFetch(list.fetchKey, ticket)

    /** Runs [change], an in-memory change, only while this is the newest load of an unchanged account. */
    fun publish(change: () -> Unit): Boolean =
        HomeCache.publish(account.context, account.key, account.generation, list.fetchKey, ticket, change)

    /**
     * Places the rows loaded so far in memory. They only fill an empty place or extend a shorter
     * partial list; a longer list, or a complete one that another load placed meanwhile, is kept.
     * Returns true when they were placed.
     */
    fun publishPartial(rows: List<SongsModel>): Boolean {
        var placed = false
        publish {
            if (HomeCache.pageMayReplace(list.id, list.held, rows)) {
                list.held = rows
                placed = true
            }
        }
        return placed
    }

    /**
     * Saves the rows loaded so far, so the list opens offline. They are stored as incomplete, so
     * they are never taken for the complete list.
     */
    fun savePartial(rows: List<SongsModel>) {
        val saved = HomeCache.saveListIfLatest(list.fetchKey, ticket) { list.savePartial(account.catalog, account.key, rows) }
        if (saved) savedRows = rows.size
    }

    /** [savePartial], when the list has grown enough since the last time. */
    fun checkpoint(rows: List<SongsModel>) {
        if (ListFreshness.worthCheckpoint(rows.size, savedRows) && account.isCurrent()) savePartial(rows)
    }

    /**
     * Saves [rows] as the complete list and places it in memory. Returns false when a newer load
     * replaced this one or the account changed; the list is then not shown either.
     */
    fun complete(rows: List<SongsModel>, signature: String): Boolean = HomeCache.completeList(
        account.context, account.key, account.generation, list.fetchKey, ticket,
        save = { list.save(account.catalog, account.key, rows, signature) },
        publishMemory = {
            list.held = rows
            HomeCache.markComplete(list.id, rows)
        },
    )

    /** Runs [change] only while no newer load completed the list since [complete]. */
    fun publishAfterComplete(change: () -> Unit): Boolean =
        HomeCache.publishIfNewestComplete(account.context, account.key, account.generation, list.fetchKey, ticket, change)
}
