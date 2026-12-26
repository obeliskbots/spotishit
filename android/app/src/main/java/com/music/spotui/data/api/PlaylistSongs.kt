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
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.music.spotui.additions.RemovedSongs
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.sharedWith
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

/** Songs asked for in one playlist page request. */
private const val PAGE = 100

/** Playlist page requests sent together when a whole playlist is read. */
private const val PAGES_AT_ONCE = 5

/**
 * The songs of a playlist: the stored copy first, then the whole list when it may have changed. A
 * request without an account, for a public playlist opened while signed out, still shows its rows
 * as long as nobody signs in meanwhile; rows are kept only for a signed-in account.
 */
internal fun playlistSongs(context: Context, playlistId: String): Flow<Response<List<SongsModel>>> = flow {
    val account = AccountRequest(context)
    val catalog = account.catalog
    val cached = HomeCache.storedPlaylistSongs(context, account.key, account.generation, playlistId)
    emitHeld(cached)
    if (playlistId.isBlank()) {
        emit(Response.Success(emptyList()))
        return@flow
    }
    val now = System.currentTimeMillis()
    val lastUpdated = catalog.playlistUpdatedAtMs(account.key, playlistId)
    val canProbe = ListFreshness.canProbePlaylist(now, catalog.playlistFullyRefreshedAtMs(account.key, playlistId))
    val outdated = cached != null && ListFreshness.outdatedRows(cached)
    if (cached != null && canProbe && !outdated && ListFreshness.isFresh(now, lastUpdated)) {
        Log.i("SpotishitCache", "playlistSongs($playlistId) revisit within freshness window (${now - lastUpdated}ms): cache=hit items=${cached.size} pageFetches=0")
        return@flow
    }
    if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
    if (!hasCatalogToken(context)) {
        if (cached == null) emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    if (cached != null && canProbe && !outdated && !mayHaveChanged(account, playlistId, cached)) return@flow
    if (cached != null) {
        Log.i("SpotishitCache", "playlistSongs($playlistId) full read: items=${cached.size} probe=$canProbe outdated=$outdated noDuration=${cached.count { it.durationMs <= 0 && it.spotifyTrackId.isNotBlank() }}")
    }
    val load = PlaylistLoad(account, playlistId, cached)
    try {
        load.run(this)
    } finally {
        load.finish()
    }
}

/** Compares the length and the first row of the playlist with those of the stored list; false also when there is no answer. */
private suspend fun mayHaveChanged(account: AccountRequest, playlistId: String, cached: List<SongsModel>): Boolean {
    val seen = HomeCache.listTicket()
    val probe = catalogRequest(account.context) { Spotify.playlistTracks(playlistId, limit = 1, offset = 0) }.getOrNull()
        ?: return false
    val signature = probe.signature
    // Only a complete list has a signature. Its length is not compared: Spotify counts rows without
    // a song in them, which the list leaves out.
    if (signature != account.catalog.playlistSignature(account.key, playlistId)) return true
    account.listUnchanged(StoredTrackList.Playlist(playlistId).fetchKey)
    // The confirmation is recorded only when no fetch of this list ran meanwhile, because the
    // list it confirms may have been replaced since.
    HomeCache.saveProbeIfQuiet(account.context, account.key, account.generation, StoredTrackList.Playlist(playlistId).fetchKey, seen) {
        account.catalog.savePlaylistMeta(account.key, playlistId, System.currentTimeMillis(), signature, false)
    }
    Log.i("SpotishitCache", "playlistSongs($playlistId) background probe unchanged (sig=$signature): cache=hit items=${cached.size} pageFetches=0")
    return false
}

/** What tells one state of a playlist from the next: its length, its first row, and its revision id when provided. */
private val SpotifyPaging<SpotifyPlaylistTrack>.signature: String
    get() = items.firstOrNull().let { head -> "$total:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}:${revisionId.orEmpty()}" }

/** One read of a whole playlist. The rows that have arrived are shown when no copy of it is stored ([cached]). */
private class PlaylistLoad(
    private val account: AccountRequest,
    private val playlistId: String,
    private val cached: List<SongsModel>?,
) {
    private val context = account.context
    private val load = TrackListLoad(account, StoredTrackList.Playlist(playlistId))
    private val songs = ArrayList<SongsModel>()
    private var pageFetches = 0

    /** Returns the ticket of this load, in every outcome, including cancellation of the request. */
    fun finish() = load.finish()

    suspend fun run(page: FlowCollector<Response<List<SongsModel>>>) {
        catalogRequest(context) { Spotify.playlistTracks(playlistId, limit = PAGE) }.fold(
            onSuccess = { first -> if (account.isUnchanged()) page.showAll(first) },
            onFailure = {
                Log.e("Api", "getPlaylistSongs failed", it)
                if (cached == null) page.emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    private suspend fun FlowCollector<Response<List<SongsModel>>>.showAll(first: SpotifyPaging<SpotifyPlaylistTrack>) {
        if (!account.believesEmpty(StoredTrackList.Playlist(playlistId).fetchKey, first.total == 0, stored = !cached.isNullOrEmpty())) return
        add(first)
        if (!readPagesAfter(first) || !account.isUnchanged()) return
        val listed = RemovedSongs.carried(songs.toList(), cached).sharedWith(cached)
        // A superseded load shows nothing, so an older list never replaces a newer one on screen.
        if (!load.complete(listed, first.signature) && !isShownSignedOut()) return
        emit(Response.Success(listed))
        Log.i("SpotishitCache", "playlistSongs($playlistId) refreshed: cache=${if (cached != null) "stale" else "miss"} items=${listed.size} pageFetches=$pageFetches sig=${first.signature}")
    }

    private fun add(page: SpotifyPaging<SpotifyPlaylistTrack>) {
        pageFetches++
        songs += page.items.mapNotNull { it.toPlaylistSong(context) }
    }

    /** Adds the pages after [first]. Returns false when reading ended before the last one. */
    private suspend fun FlowCollector<Response<List<SongsModel>>>.readPagesAfter(first: SpotifyPaging<SpotifyPlaylistTrack>): Boolean {
        var offset = first.items.size
        var listed = false
        try {
            while (offset < first.total) {
                if (cached == null && !showLoaded()) return false
                if (offset == 0 || NetworkNotice.isPoorOrOffline(context)) return false
                // The next pages are requested together, a few at a time, and added in order.
                // Reading stops at the first page that fails or comes back empty; after a short
                // page the next round starts where it ended.
                val offsets = (0 until PAGES_AT_ONCE).map { offset + it * PAGE }.filter { it < first.total }
                for ((index, page) in pagesAt(offsets).withIndex()) {
                    if (offset != offsets[index]) break
                    if (page == null || page.items.isEmpty()) return false
                    add(page)
                    offset += page.items.size
                }
            }
            listed = true
            return true
        } finally {
            // Loading stopped early (no connection, a failed page, or the screen was left): keep
            // every row loaded so far for offline use.
            if (!listed && cached == null && songs.size > load.savedRows && account.isCurrent()) load.savePartial(songs.toList())
        }
    }

    private suspend fun pagesAt(offsets: List<Int>): List<SpotifyPaging<SpotifyPlaylistTrack>?> = coroutineScope {
        offsets.map { at ->
            async { catalogRequest(context) { Spotify.playlistTracks(playlistId, limit = PAGE, offset = at) }.getOrNull() }
        }.awaitAll()
    }

    /** Shows and saves the rows loaded so far; false when the account changed. */
    private suspend fun FlowCollector<Response<List<SongsModel>>>.showLoaded(): Boolean {
        if (!account.isUnchanged()) return false
        val loaded = songs.toList()
        // Shown before the checkpoint is written, so a slow write cannot delay the rows past an
        // account change.
        if (load.publishPartial(loaded) || isShownSignedOut()) emit(Response.Success(loaded))
        load.checkpoint(loaded)
        return true
    }

    /** Whether rows that are kept nowhere are shown: nobody is signed in, and this is the newest load. */
    private fun isShownSignedOut(): Boolean = account.key.isBlank() && account.isUnchanged() && load.isNewest()
}
