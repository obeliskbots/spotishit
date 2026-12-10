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

import com.music.spotui.data.api.Api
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

    /**
     * Returns the stored header of a playlist from the feed snapshot of the
     * signed-in account, or null when the playlist has not been cached.
     */
    fun getCachedPlaylist(playlistId: String): AlbumsModel? =
        Api.HomeCache.playlists[playlistId]
            ?: api.feedCache.playlist(api.accountCacheKey(), playlistId)?.also {
                Api.HomeCache.playlists[playlistId] = it
            }

    /**
     * Returns the stored track list of a playlist from the feed snapshot of the
     * signed-in account. The result is empty when nothing has been stored.
     */
    fun getCachedPlaylistSongs(playlistId: String): List<SongsModel> =
        Api.HomeCache.playlistSongs[playlistId]
            ?: api.feedCache.playlistSongs(api.accountCacheKey(), playlistId)?.also {
                Api.HomeCache.playlistSongs[playlistId] = it
            }
            ?: emptyList()

    /**
     * Returns the stored Liked Songs track list from the in-memory or on-disk feed
     * snapshot of the signed-in account, or null when nothing has been cached yet.
     */
    fun getCachedLikedSongs(): List<SongsModel>? =
        Api.HomeCache.likedSongs
            ?: api.feedCache.likedSongs(api.accountCacheKey())?.also {
                Api.HomeCache.likedSongs = it
            }

    suspend fun provideAlbums() = api.getAlbums()

    suspend fun provideHomeFeed() = api.getHomeFeed()

    suspend fun provideArtists() = api.getArtists()

    suspend fun provideSongs() = api.getSongs()

    suspend fun searchSongs(query: String) = api.searchTracks(query)

    suspend fun searchEverything(query: String) = api.searchEverything(query)

    suspend fun provideAlbumSongs(albumName: String, artist: String = "") = api.getAlbumSongs(albumName, artist)

    suspend fun provideArtistSongs(artistName: String) = api.getArtistSongs(artistName)

    suspend fun provideArtistOverview(artistName: String, artistId: String = "") = api.getArtistOverview(artistName, artistId)

    suspend fun providePlaylistSongs(playlistId: String) = api.getPlaylistSongs(playlistId)

    suspend fun providePlaylist(playlistId: String) = api.getPlaylist(playlistId)

    suspend fun provideShowEpisodes(showId: String) = api.getShowEpisodes(showId)

    suspend fun provideShow(showId: String) = api.getShow(showId)

    suspend fun provideLibrary(force: Boolean = false) = api.getLibrary(force)

    suspend fun provideFollowedArtists(force: Boolean = false) = api.getFollowedArtists(force)

    suspend fun provideCategoryPlaylists(genre: String) = api.getCategoryPlaylists(genre)

    suspend fun provideRecommendations(seedTrackIds: List<String>) = api.getRecommendations(seedTrackIds)

    suspend fun provideLikedSongs() = api.getLikedSongs()

    suspend fun provideAccount(force: Boolean = false) = api.getAccount(force)

    suspend fun provideCanvasUrl(trackId: String) = api.getCanvasUrl(trackId)
}
