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

package com.music.spotui.ui.repository

import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.Additions
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import javax.inject.Inject

/**
 * Single entry point the view models and the media service use to read
 * content. Network reads are forwarded to [Api], which returns cold flows of
 * [com.music.spotui.data.api.Response] values. The `getCached…` functions read
 * the on-disk feed snapshot of the signed-in account without touching the
 * network.
 */
class AppRepository @Inject constructor(private val api: Api) {

    /** The application context of the repository's [Api]. */
    internal val appContext: android.content.Context get() = api.appContext

    /** The playlist header held in memory, or null; never reads the disk. */
    fun memoryPlaylist(playlistId: String): AlbumsModel? = HomeCache.playlists[playlistId]

    /** The playlist track list held in memory, or null; never reads the disk. */
    fun memoryPlaylistSongs(playlistId: String): List<SongsModel>? = HomeCache.playlistSongs[playlistId]

    /**
     * Returns the stored header of a playlist from the feed snapshot of the
     * signed-in account, or null when the playlist has not been cached.
     */
    fun getCachedPlaylist(playlistId: String): AlbumsModel? {
        HomeCache.playlists[playlistId]?.let { return it }
        val (key, generation) = scope()
        return api.readCurrent(key, generation, { api.feedCache.playlist(key, playlistId) }) { saved ->
            if (HomeCache.playlists[playlistId] == null) HomeCache.playlists[playlistId] = saved
        }
    }

    /**
     * Returns the stored track list of a playlist from the feed snapshot of the
     * signed-in account. The result is empty when nothing has been stored.
     */
    fun getCachedPlaylistSongs(playlistId: String): List<SongsModel> {
        HomeCache.playlistSongs[playlistId]?.let { return it }
        val (key, generation) = scope()
        return HomeCache.storedPlaylistSongs(appContext, key, generation, playlistId).orEmpty()
    }

    /**
     * Returns the stored Liked Songs track list from the in-memory or on-disk feed
     * snapshot of the signed-in account, with the like changes that wait to be sent and the liked
     * songs of other engines, or null when nothing has been cached yet.
     */
    fun getCachedLikedSongs(): List<SongsModel>? {
        val (key, generation) = scope()
        val cached = HomeCache.likedSongs ?: api.readCurrent(key, generation, { api.feedCache.likedSongs(key) }) { saved ->
            if (HomeCache.likedSongs == null) HomeCache.likedSongs = saved
        }
        return cached?.let { LikedAdditions.join(appContext, api.applyConfirmedCached(it, key)) }
    }

    /**
     * The signed-in account key and the account data generation, read before a snapshot is
     * read from disk. A snapshot is returned and placed in memory only while both are
     * unchanged after the read, so a list read for an account that signed out meanwhile is
     * dropped. The generation is read first, so a key read just before a change is never
     * paired with the generation that follows it.
     */
    private fun scope(): Pair<String, Long> {
        val generation = HomeCache.generation()
        return api.accountCacheKey() to generation
    }

    suspend fun provideAlbums(force: Boolean = false) = api.getAlbums(force)

    suspend fun provideHomeFeed(force: Boolean = false) = api.getHomeFeed(force)

    suspend fun provideArtists(force: Boolean = false) = api.getArtists(force)

    suspend fun searchEverything(query: String) = api.searchEverything(query)

    suspend fun provideAlbumSongs(albumName: String, artist: String = "") = api.getAlbumSongs(albumName, artist)

    suspend fun provideAlbumPage(albumName: String, artist: String = "", id: String = "") = api.getAlbumPage(albumName, artist, id)

    suspend fun provideArtistSongs(artistName: String) = api.getArtistSongs(artistName)

    suspend fun provideArtistOverview(artistName: String, artistId: String = "") = api.getArtistOverview(artistName, artistId)

    /** The songs of a playlist as Spotify lists them; see [provideJoinedPlaylistSongs] for playing them. */
    suspend fun providePlaylistSongs(playlistId: String) = api.getPlaylistSongs(playlistId)

    /** The songs of a playlist together with those the listener added to it on this phone. */
    suspend fun provideJoinedPlaylistSongs(playlistId: String) =
        Additions.joined(appContext, playlistId, api.getPlaylistSongs(playlistId))

    /** The held songs [rows] of a playlist together with those the listener added to it on this phone. */
    fun joinAdditions(playlistId: String, rows: List<SongsModel>): List<SongsModel> {
        if (rows.isEmpty()) return rows
        Additions.load(appContext)
        return AdditionRows.join(rows, Additions.of(playlistId), whole = true)
    }

    suspend fun providePlaylist(playlistId: String, firstSongs: suspend (List<SongsModel>) -> Unit = {}) =
        api.getPlaylist(playlistId, firstSongs)

    suspend fun provideLibrary(force: Boolean = false) = api.getLibrary(force)

    suspend fun provideFollowedArtists(force: Boolean = false) = api.getFollowedArtists(force)

    suspend fun provideCategoryPlaylists(genre: String) = api.getCategoryPlaylists(genre)

    suspend fun provideRecommendations(seedTrackIds: List<String>) = api.getRecommendations(seedTrackIds)

    /** Liked Songs as Spotify lists them; see [provideJoinedLikedSongs] for showing and playing them. */
    suspend fun provideLikedSongs() = api.getLikedSongs()

    /** Liked Songs together with those from other engines, which are kept on this phone. */
    suspend fun provideJoinedLikedSongs() = LikedAdditions.joined(appContext, api.getLikedSongs())

    suspend fun provideAccount(force: Boolean = false) = api.getAccount(force)

    suspend fun provideCanvasUrl(trackId: String) = api.getCanvasUrl(trackId)
}
