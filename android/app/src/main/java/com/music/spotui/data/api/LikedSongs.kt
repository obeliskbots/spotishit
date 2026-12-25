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
import com.metrolist.spotify.models.SpotifySavedTrack
import com.music.spotui.additions.RemovedSongs
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.sharedWith
import com.music.spotui.data.preferences.ConfirmedLikeRules
import com.music.spotui.data.preferences.ConfirmedLikeStore
import com.music.spotui.data.preferences.addLikedSongIdsQuietly
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.removeLikedSongIdsQuietly
import com.music.spotui.data.preferences.staleLikedSongIds
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

/** Songs asked for in one request for a page of Liked Songs. */
private const val PAGE = 50

/** The Liked Songs of the signed-in account; see [Api.getLikedSongs]. */
internal fun likedSongs(context: Context): Flow<Response<List<SongsModel>>> = flow {
    val account = AccountRequest(context)
    val catalog = account.catalog
    val cached = account.read({ HomeCache.likedSongs ?: catalog.likedSongs(account.key)?.let(SongPlayer::asQueued) }) {
        if (HomeCache.likedSongs == null) HomeCache.likedSongs = it
    }
    emitHeld(cached?.let { withConfirmedLikes(context, it, account.key) })
    val now = System.currentTimeMillis()
    val lastUpdated = catalog.likedSongsUpdatedAtMs(account.key)
    val outdated = cached != null && ListFreshness.outdatedRows(cached)
    if (cached != null && !outdated && ListFreshness.isFresh(now, lastUpdated)) {
        Log.i("SpotishitCache", "likedSongs revisit within freshness window (${now - lastUpdated}ms): cache=hit items=${cached.size} pageFetches=0")
        return@flow
    }
    if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
    if (!hasAccountToken(context)) {
        if (cached == null) emit(Response.Error("Spotify not authenticated"))
        return@flow
    }
    if (cached != null && !outdated && !mayHaveChanged(account, cached)) return@flow
    val load = LikedLoad(account, cached, known = cached?.takeUnless { outdated })
    try {
        load.run(this)
    } finally {
        load.finish()
    }
}

/**
 * A stored list with the confirmed removals of [accountKey] and its likes that wait to be sent
 * applied, so an older list cannot bring back a song whose removal was confirmed or still waits.
 */
internal fun withConfirmedLikes(context: Context, cached: List<SongsModel>, accountKey: String): List<SongsModel> =
    ConfirmedLikeRules.applyCached(
        SnapshotEdits.withSongsFirst(SpotifySync.waitingSongs(context, accountKey), cached),
        SpotifySync.likeChanges(context, accountKey),
    ) { it.id.toString() }

/** Compares the length and the first row of Liked Songs with those of the stored list; false also when there is no answer. */
private suspend fun mayHaveChanged(account: AccountRequest, cached: List<SongsModel>): Boolean {
    val seen = HomeCache.listTicket()
    val probe = catalogRequest(account.context) { Spotify.likedSongs(limit = 1, offset = 0) }.getOrNull() ?: return false
    val signature = probe.signature
    // Only a complete list has a signature. Its length is not compared: Spotify counts rows without
    // a song in them, which the list leaves out.
    val matchesSignature = signature == account.catalog.likedSongsSignature(account.key)
    val matchesRows = cached.size == probe.total &&
        cached.firstOrNull()?.spotifyTrackId == probe.items.firstOrNull()?.track?.id.orEmpty()
    if (!matchesSignature && !matchesRows) return true
    account.listUnchanged(HomeCache.LIKED_LIST_KEY)
    HomeCache.saveProbeIfQuiet(account.context, account.key, account.generation, HomeCache.LIKED_LIST_KEY, seen) {
        account.catalog.saveLikedSongsMeta(account.key, System.currentTimeMillis(), signature)
    }
    Log.i("SpotishitCache", "likedSongs background probe unchanged (sig=$signature): cache=hit items=${cached.size} pageFetches=0")
    return false
}

/** What tells one state of Liked Songs from the next: its length and its first row. */
private val SpotifyPaging<SpotifySavedTrack>.signature: String
    get() = items.firstOrNull().let { head -> "$total:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}" }

/**
 * One read of Liked Songs. The rows that have arrived are shown when no copy is stored ([cached]).
 * [known] is the stored copy whose end need not be requested when it has not changed.
 */
private class LikedLoad(
    private val account: AccountRequest,
    private val cached: List<SongsModel>?,
    private val known: List<SongsModel>?,
) {
    private val context = account.context
    private val load = TrackListLoad(account, StoredTrackList.LikedSongs)
    private val songs = ArrayList<SongsModel>()

    /**
     * The rows of Spotify's list that [songs] accounts for. A row without a song in it is not
     * among the songs, but the next page starts after it as well.
     */
    private var offset = 0
    private var pageFetches = 0

    /** Returns the ticket of this load, in every outcome, including cancellation of the request. */
    fun finish() = load.finish()

    suspend fun run(page: FlowCollector<Response<List<SongsModel>>>) {
        catalogRequest(context) { Spotify.likedSongs(limit = PAGE) }.fold(
            onSuccess = { first -> if (account.isCurrent()) page.showAll(first) },
            onFailure = {
                Log.e("Api", "getLikedSongs failed", it)
                if (cached == null) page.emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    private suspend fun FlowCollector<Response<List<SongsModel>>>.showAll(first: SpotifyPaging<SpotifySavedTrack>) {
        if (!account.believesEmpty(HomeCache.LIKED_LIST_KEY, first.total == 0, stored = !cached.isNullOrEmpty())) return
        add(first, first.total)
        if (cached == null) {
            val loaded = merged()
            // Shown before the checkpoint is written, so a slow write cannot delay the rows past
            // an account change.
            if (load.publishPartial(loaded)) emit(Response.Success(loaded))
            if (account.isCurrent()) load.savePartial(loaded)
        }
        readPagesAfter(first)
        if (!account.isCurrent()) return
        if (offset >= first.total) showComplete(first.signature)
        else if (cached == null) merged().let { if (it.size > load.savedRows) load.savePartial(it) }
    }

    private suspend fun FlowCollector<Response<List<SongsModel>>>.readPagesAfter(first: SpotifyPaging<SpotifySavedTrack>) {
        while (offset < first.total && offset > 0 && !NetworkNotice.isPoorOrOffline(context)) {
            val page = catalogRequest(context) { Spotify.likedSongs(limit = PAGE, offset = offset) }.getOrNull()
            if (page == null || page.consumedRows == 0 || !account.isCurrent()) return
            add(page, first.total)
            if (cached == null && offset < first.total) {
                val loaded = merged()
                if (load.publishPartial(loaded)) emit(Response.Success(loaded))
                load.checkpoint(loaded)
            }
        }
    }

    /** Adds the songs of [page], and the rest of a list of [total] rows when the stored copy goes on in the same way. */
    private fun add(page: SpotifyPaging<SpotifySavedTrack>, total: Int) {
        pageFetches++
        val rows = page.items.map { it.toLikedSong(context) }
        rememberLiked(rows)
        songs += rows
        offset = page.nextOffset
        unchangedRest(total - offset)?.let { rest ->
            songs += rest
            offset = total
        }
    }

    /**
     * The end of the stored list, when it goes on after the last of the loaded songs with as many
     * songs as are [missing]: nothing has changed there then, and it need not be requested.
     */
    private fun unchangedRest(missing: Int): List<SongsModel>? {
        val last = songs.lastOrNull()?.spotifyTrackId?.takeIf(String::isNotBlank)
        if (known == null || last == null || missing <= 0) return null
        val at = known.indexOfFirst { it.spotifyTrackId == last }
        return if (at >= 0 && known.size - (at + 1) == missing) known.subList(at + 1, known.size) else null
    }

    /**
     * Saves and shows the complete list and reconciles the liked preference with it. The list, its
     * refresh time and the preference change together, and only for the newest load of the account
     * that started it: a superseded load, or one that finishes after another account signed in,
     * changes none of them and shows nothing.
     */
    private suspend fun FlowCollector<Response<List<SongsModel>>>.showComplete(signature: String) {
        val listed = merged().sharedWith(cached)
        val freshIds = songs.mapTo(HashSet()) { it.id.toString() }
        if (!load.complete(listed, signature)) return
        emit(Response.Success(listed))
        // The confirmed likes of this account follow the list outside the account lock; they are
        // stored under its key. The liked preference, which the whole app reads, is reconciled
        // under the lock only while the account that loaded the list is still signed in.
        ConfirmedLikeStore.confirm(context, account.key, freshIds)
        val keep = listed.mapTo(HashSet()) { it.id.toString() }
        SpotifySync.likeChanges(context, account.key).values.filter { it.saved }.mapTo(keep) { it.songId }
        val stale = staleLikedSongIds(context, keep)
        if (stale.isNotEmpty()) load.publishAfterComplete { removeLikedSongIdsQuietly(context, stale) }
        Log.i("SpotishitCache", "likedSongs refreshed: cache=${if (cached != null) "stale" else "miss"} items=${listed.size} pageFetches=$pageFetches sig=$signature")
    }

    /**
     * Stores the liked preference of [rows], except songs whose confirmed removal is still
     * recent. Only the newest load of Liked Songs for the signed-in account changes it.
     */
    private fun rememberLiked(rows: List<SongsModel>) {
        val recent = SpotifySync.likeChanges(context, account.key)
        // Read before the lock, which then covers only the preference write.
        val ids = rows.map { it.id.toString() }
            .filter { recent[it]?.saved != false && !isSongLiked(context, it) }
        if (ids.isEmpty()) return
        var added: List<String> = emptyList()
        // One preference write under the lock; listeners are told after it is released.
        load.publish { added = addLikedSongIdsQuietly(context, ids) }
        // Screens are not told about likes of an account that was replaced meanwhile.
        if (added.isEmpty() || !account.isCurrent()) return
        added.forEach { LikeBus.changed(context, it, true) }
    }

    /**
     * The songs loaded so far, with the rows that the connected recording plugin added but the web
     * library does not return yet, and then with the confirmed like changes of the account.
     */
    private fun merged(): List<SongsModel> {
        val fresh = RemovedSongs.carried(songs.toList(), cached)
        return ConfirmedLikeRules.applyFresh(
            if (cached == null) fresh else recorded(fresh, cached),
            SnapshotEdits.withSongsFirst(SpotifySync.waitingSongs(context, account.key), cached.orEmpty()),
            SpotifySync.likeChanges(context, account.key),
        ) { it.id.toString() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun recorded(fresh: List<SongsModel>, cached: List<SongsModel>): List<SongsModel> =
        ProviderBridge.current().mergeLikedSongs(fresh, cached) as List<SongsModel>
}
