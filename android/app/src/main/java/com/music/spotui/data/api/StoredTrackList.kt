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

import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.SongsModel

/**
 * One track list of the signed-in account and where it is kept: in memory ([held]) and in the
 * offline catalog. [fetchKey] names its running loads (see [ListTickets]), [id] its record as a
 * complete list (see [HomeCache.markComplete]).
 */
internal sealed class StoredTrackList(val fetchKey: String, val id: String) {
    /** The copy in memory; changed only inside [HomeCache.publish]. */
    abstract var held: List<SongsModel>?

    /** Saves the whole list and then, when it was written, the time and [signature] of this refresh. */
    abstract fun save(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>, signature: String)

    /** Saves the rows loaded so far as an incomplete list; returns whether they were written. */
    abstract fun savePartial(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>): Boolean

    /** Rewrites the stored list with [change], keeping it complete or partial as it was. */
    abstract fun edit(catalog: FeedSnapshotCache, accountKey: String, change: (List<SongsModel>) -> List<SongsModel>)

    /** Marks the stored list as needing a comparison with the library on its next open. */
    abstract fun invalidate(catalog: FeedSnapshotCache, accountKey: String)

    object LikedSongs : StoredTrackList(HomeCache.LIKED_LIST_KEY, HomeCache.LIKED_LIST) {
        override var held: List<SongsModel>? by HomeCache::likedSongs

        override fun save(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>, signature: String) {
            if (catalog.saveLikedSongs(accountKey, songs)) {
                catalog.saveLikedSongsMeta(accountKey, System.currentTimeMillis(), signature)
            }
        }

        override fun savePartial(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>): Boolean =
            catalog.savePartialLikedSongs(accountKey, songs)

        override fun edit(catalog: FeedSnapshotCache, accountKey: String, change: (List<SongsModel>) -> List<SongsModel>) {
            catalog.editLikedSongs(accountKey, change)
        }

        override fun invalidate(catalog: FeedSnapshotCache, accountKey: String) = catalog.invalidateLikedSongs(accountKey)
    }

    class Playlist(private val playlistId: String) : StoredTrackList("playlist:$playlistId", "playlist:$playlistId") {
        override var held: List<SongsModel>?
            get() = HomeCache.playlistSongs[playlistId]
            set(songs) {
                if (songs != null) HomeCache.playlistSongs[playlistId] = songs else HomeCache.playlistSongs.remove(playlistId)
            }

        override fun save(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>, signature: String) {
            if (catalog.savePlaylistSongs(accountKey, playlistId, songs)) {
                catalog.savePlaylistMeta(accountKey, playlistId, System.currentTimeMillis(), signature, true)
            }
        }

        override fun savePartial(catalog: FeedSnapshotCache, accountKey: String, songs: List<SongsModel>): Boolean =
            catalog.savePartialPlaylistSongs(accountKey, playlistId, songs)

        override fun edit(catalog: FeedSnapshotCache, accountKey: String, change: (List<SongsModel>) -> List<SongsModel>) {
            catalog.editPlaylistTracks(accountKey, playlistId, change)
        }

        override fun invalidate(catalog: FeedSnapshotCache, accountKey: String) = catalog.invalidatePlaylist(accountKey, playlistId)
    }
}
