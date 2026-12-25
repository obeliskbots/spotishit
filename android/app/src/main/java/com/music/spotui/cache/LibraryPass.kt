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

import android.content.Context
import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.update.NetworkNotice
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/** The songs of a list that can be cached ahead, each once. */
internal fun List<SongsModel>.cacheable(): List<SongsModel> =
    filter { it.spotifyTrackId.length == 22 && it.url.isNotBlank() }.distinctBy { it.spotifyTrackId }

/** Offers intros of playlists to the [queue]: of one that was opened, and of the library while nothing else is asked for. */
internal class LibraryPass(private val queue: PrefetchQueue, private val lane: LicenceLane) {
    /** For phones with little memory: how far the rows after the first ones of each list were offered. */
    private val libraryOffsets = ConcurrentHashMap<String, Int>()

    /** The source of the list last given to [PlaybackCache.retainLikedIntros]; used on the timer thread. */
    @Volatile
    private var retainedLiked: LikedSource? = null

    /**
     * Where a Liked Songs list came from: the list held in memory (compared by identity and not
     * kept alive by this record) or, when none was held, the stamp of the saved list.
     */
    private class LikedSource(list: List<SongsModel>?, private val stamp: String) {
        private val list = list?.let { WeakReference(it) }

        fun sameAs(other: LikedSource): Boolean = stamp == other.stamp && list?.get() === other.list?.get()
    }

    /** Offers the intros of Liked Songs and the playlists opened most, from what the phone has saved of them. */
    fun run(context: Context) {
        if (!PrefetchPlan.enabled(context) || BuildConfig.IS_TV) return
        val api = Api(context)
        val account = api.accountCacheKey()
        if (account.isBlank()) {
            PlaybackCache.retainLikedIntros(emptyList())
            retainedLiked = null
            return
        }
        val conditions = BackgroundBudget.conditions(context)
        val passAllowed = PrefetchPlan.allowsLibraryPass(conditions) && !NetworkNotice.isPoorOrOffline(context)
        val liked = likedToRetain(api, account, passAllowed) ?: return
        if (!passAllowed) return
        val lowEnd = BackgroundBudget.lowEndDevice(context)
        if (lowEnd && queue.size >= LOW_END_LIBRARY_BATCH_LIMIT) return
        val generation = queue.generation
        val frequent = ListeningSignals.frequentPlaylists().map { it to api.feedCache.playlistSongs(account, it).orEmpty() }
        if (!lowEnd) lane.fill(context, liked, frequent.flatMap { it.second })
        val limit = CacheSettings.songBudgetBytes(context)
        var libraryBudget = LOW_END_LIBRARY_BATCH_LIMIT
        for ((listKey, songs) in frequent + (LIKED to liked)) {
            if (generation != queue.generation || api.accountCacheKey() != account || libraryBudget <= 0) return
            val candidates = songs.cacheable()
            val count = PrefetchPlan.playlistIntroCount(conditions, candidates.size, familiar = true, cacheLimitBytes = limit)
            if (lowEnd) {
                libraryBudget -= offerSlice(listKey, candidates, count, libraryBudget, queue.nextBatch(), generation)
            } else {
                if (count > PrefetchPlan.PLAYLIST_HEAD_ROWS) {
                    Log.i(PREFETCH_TAG, "library intro pass scheduled for ${candidates.size} tracks (target=$count, liked=${listKey == LIKED})")
                }
                offerIntros(candidates, count, queue.nextBatch(), generation)
            }
        }
    }

    /**
     * Liked Songs, whose kept intros are renewed, or null when there is nothing to do. The list in
     * memory is used when present, so the saved copy is not read a second time. When no pass can
     * run and the list is the one the kept intros were last taken from, the saved list is neither
     * read nor parsed: this runs every 20 minutes.
     */
    private fun likedToRetain(api: Api, account: String, passAllowed: Boolean): List<SongsModel>? {
        val inMemory = HomeCache.likedSongs
        val source = LikedSource(inMemory, if (inMemory == null) api.feedCache.likedSongsStamp(account) else "")
        if (!passAllowed && retainedLiked?.sameAs(source) == true) return null
        val liked = (inMemory ?: api.feedCache.likedSongs(account)).orEmpty()
        PlaybackCache.retainLikedIntros(liked)
        retainedLiked = source
        return liked
    }

    /**
     * Offers intros of [count] of the [songs]: the first [headRows] at once, then rows spread over
     * the list. Ends when the waiting songs were dropped after [generation].
     */
    fun offerIntros(songs: List<SongsModel>, count: Int, batch: Long, generation: Long, headRows: Int = PrefetchPlan.PLAYLIST_HEAD_ROWS) {
        val head = minOf(headRows, count)
        for (index in 0 until head) {
            if (generation != queue.generation) return
            queue.offer(songs[index], Tier.CONTEXT, wholeSong = false, batch = batch, index = index)
        }
        PrefetchPlan.playlistWarmOrder(songs.size).filter { it >= head }.take(count - head).forEachIndexed { index, row ->
            if (generation != queue.generation) return
            queue.offer(songs[row], Tier.LIBRARY, wholeSong = false, batch = batch, index = index)
        }
    }

    /**
     * The same for phones with little memory: at most [budget] songs, and after the first rows it
     * continues where the last pass over the list [listKey] ended. Returns how many were added.
     */
    fun offerSlice(listKey: String, songs: List<SongsModel>, count: Int, budget: Int, batch: Long, generation: Long): Int {
        if (budget <= 0 || count <= 0 || songs.isEmpty()) return 0
        val head = minOf(PrefetchPlan.PLAYLIST_HEAD_ROWS, count)
        var queued = 0
        for (index in 0 until head) {
            if (generation != queue.generation || queued >= budget) return queued
            if (queue.offer(songs[index], Tier.CONTEXT, wholeSong = false, batch = batch, index = index)) queued++
        }
        val totalTail = count - head
        if (totalTail == 0 || queued >= budget) return queued
        val startOffset = (libraryOffsets[listKey] ?: 0) % totalTail
        var advanced = 0
        val rows = PrefetchPlan.playlistWarmOrder(songs.size).filter { it >= head }.take(totalTail).drop(startOffset)
        for (row in rows) {
            if (queued >= budget) break
            if (generation != queue.generation) return queued
            advanced++
            if (queue.offer(songs[row], Tier.LIBRARY, wholeSong = false, batch = batch, index = startOffset + advanced)) queued++
        }
        libraryOffsets[listKey] = (startOffset + advanced) % totalTail
        return queued
    }

    private companion object {
        const val LIKED = "liked"
        const val LOW_END_LIBRARY_BATCH_LIMIT = 80
    }
}
