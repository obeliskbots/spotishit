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

import android.content.Context
import androidx.core.content.edit
import com.metrolist.spotify.Spotify
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The playlists, albums and artists of the account's library, the last added first. The library
 * itself is kept in the order of its last use, so this order is read on its own and only when it
 * is needed: the order of what is known stays as it is until something is added.
 */
internal object AddedOrder {
    private const val PREFS = "spotishit_added_order"
    private const val ACCOUNT = "account"
    private const val IDS = "ids"
    private const val ORDER = "Recently Added"
    private const val PAGE = 50

    private val lock = Mutex()

    /** Ids that the service does not name either, such as those of lists made on this device. */
    private val unknown = HashSet<String>()

    /** Reads the order from the service, null when that fails; replaced by tests. */
    internal var read: suspend (Context) -> List<String>? = ::fetch

    /** The place of each id, for a library that holds [ids]. Without a connection it is the order known before. */
    suspend fun places(context: Context, ids: Collection<String>): Map<String, Int> = lock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val account = HomeCache.accountCacheKey(context)
        var known = prefs.getString(IDS, null).takeIf { prefs.getString(ACCOUNT, null) == account }?.split('\n').orEmpty()
        val new = ids - known.toSet() - unknown
        if (new.isNotEmpty()) {
            read(context)?.let { fresh ->
                known = fresh
                unknown += new - fresh.toSet()
                prefs.edit { putString(ACCOUNT, account).putString(IDS, fresh.joinToString("\n")) }
            }
        }
        known.withIndex().associate { (place, id) -> id to place }
    }

    private suspend fun fetch(context: Context): List<String>? {
        if (!hasAccountToken(context)) return null
        val playlists = fetchAllPages { at -> catalogRequest(context) { Spotify.myPlaylists(PAGE, at, order = ORDER) } }.getOrNull() ?: return null
        val albums = fetchAllPages { at -> catalogRequest(context) { Spotify.myAlbums(PAGE, at, ORDER) } }.getOrNull() ?: return null
        val artists = fetchAllPages { at -> catalogRequest(context) { Spotify.myArtists(PAGE, at, ORDER) } }.getOrNull() ?: return null
        return playlists.map { it.id } + albums.map { it.id } + artists.map { it.id }
    }
}
