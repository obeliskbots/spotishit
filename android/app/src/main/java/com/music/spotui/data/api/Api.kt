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
import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * Reads the Spotify web endpoints used by the app and keeps a per-account copy
 * of the home, library and search data in [FeedSnapshotCache].
 *
 * Every list that belongs to the signed-in account is cached by the SHA-256
 * hash of the `sp_dc` cookie, so switching accounts never shows the previous
 * account's data. Reads emit the in-memory copy first, then a snapshot from
 * disk, and finally a refreshed response when the network is available. An
 * offline snapshot replaces the whole flow while the device has no usable
 * connection (see [OfflineAnswers]).
 */
class Api @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val offline = OfflineAnswers(context)
    private val home = HomePages(context)
    private val library = LibraryPages(context)

    /** The application context this instance was created with. */
    internal val appContext: Context get() = context

    /**
     * Persistent per-account snapshot of the home feed and library. It is
     * shared with the service layer so that cached rows can be read without a
     * network request.
     */
    val feedCache: FeedSnapshotCache by lazy { HomeCache.persistent(context) }

    /**
     * Returns the snapshot key of the signed-in account, or an empty string. The in-memory
     * account data is dropped first when it was loaded for another key (see [HomeCache.checkScope]).
     */
    fun accountCacheKey(): String = HomeCache.scopedAccountKey(context)

    /** [HomeCache.readCurrent] with the context of this instance. */
    internal fun <T : Any> readCurrent(accountKey: String, generation: Long, read: () -> T?, keep: (T) -> Unit = {}): T? =
        HomeCache.readCurrent(context, accountKey, generation, read, keep)

    /** New releases for Home. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getAlbums(force: Boolean = false): Flow<Response<List<AlbumsModel>>> =
        offline.saved("getAlbums") { feedCache.albums(it) } ?: home.albums(force)

    /** Top artists for Home. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getArtists(force: Boolean = false): Flow<Response<List<ArtistsModel>>> =
        offline.saved("getArtists") { feedCache.artists(it) } ?: home.artists(force)

    /** The Home feed. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getHomeFeed(force: Boolean = false): Flow<Response<HomeFeedModel>> =
        offline.saved("getHomeFeed") { HomeCache.home ?: feedCache.home(it) } ?: home.feed(force)

    suspend fun getLibrary(force: Boolean = false): Flow<Response<List<LibraryEntry>>> =
        offline.saved("getLibrary") { LibraryShortcuts.before(feedCache.library(it).orEmpty()) } ?: library.entries(force)

    suspend fun getFollowedArtists(force: Boolean = false): Flow<List<ArtistsModel>> =
        offline.saved("getFollowedArtists") { feedCache.followedArtists(it) }
            ?.map { (it as? Response.Success)?.data.orEmpty() }
            ?: library.followedArtists(force)

    suspend fun getAccount(force: Boolean = false): Flow<Response<AccountModel>> =
        offline.saved("getAccount") { feedCache.account(it) } ?: library.account(force)

    /**
     * The Liked Songs list of the signed-in account. The cached snapshot is emitted
     * first, with confirmed removals applied, then each library page as it arrives.
     * Like changes that Spotify has confirmed (see
     * [com.music.spotui.data.preferences.ConfirmedLikeStore]) and like choices
     * that still wait to be sent (see [LikeQueue]; [SpotifySync.likeChanges]) are applied to
     * every emission, so an older snapshot or page cannot bring back a song whose
     * removal was confirmed or is still waiting, however long it waits. When every
     * page has arrived, the liked preference is reconciled with the list.
     */
    suspend fun getLikedSongs(): Flow<Response<List<SongsModel>>> =
        offline.saved("getLikedSongs") { key ->
            (HomeCache.likedSongs ?: feedCache.likedSongs(key))?.let { withConfirmedLikes(context, it, key) }
        } ?: likedSongs(context)

    /** The songs of [playlistId]: the cached snapshot first, then the whole list when it may have changed. */
    suspend fun getPlaylistSongs(playlistId: String): Flow<Response<List<SongsModel>>> =
        offline.savedPlaylist("getPlaylistSongs", playlistId) { feedCache.playlistSongs(it, playlistId) }
            ?: playlistSongs(context, playlistId)

    /**
     * The header of [playlistId]. The answer also holds the first rows of the playlist, which come
     * before the answer with the whole list does: [firstSongs] is given them.
     */
    suspend fun getPlaylist(
        playlistId: String,
        firstSongs: suspend (List<SongsModel>) -> Unit = {},
    ): Flow<Response<AlbumsModel>> =
        offline.savedPlaylist("getPlaylist", playlistId) { feedCache.playlist(it, playlistId) }
            ?: playlistHeader(context, playlistId, firstSongs)

    /** [HomeCache.likedSongs] or a stored copy of them with the like changes of [accountKey] applied. */
    internal fun applyConfirmedCached(cached: List<SongsModel>, accountKey: String): List<SongsModel> =
        withConfirmedLikes(context, cached, accountKey)

    suspend fun searchTracks(query: String): Flow<Response<List<SongsModel>>> =
        offline.search(query) ?: searchedSongs(context, query)

    suspend fun searchEverything(query: String): Flow<Response<SearchResults>> = searchedEverything(context, query)

    /** Songs to play after the songs [seedTrackIds], or none when nothing fits. */
    suspend fun getRecommendations(seedTrackIds: List<String>): List<SongsModel> = suggestedSongs(context, seedTrackIds)

    /** Songs like the song [trackId], the most alike first. */
    suspend fun getSongsLike(trackId: String): List<SongsModel> = songsLike(context, trackId)

    suspend fun getCategoryPlaylists(genre: String): Flow<Response<List<LibraryEntry>>> = flow {
        if (genre.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        // A category saved by the Search warm-up (or an earlier visit) shows at once; a day-old or
        // missing one is looked up again.
        BrowseTileImages.cachedPage(genre)?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (BrowseTileImages.isFresh(genre)) return@flow
        val page = runCatching { BrowseTileImages.pageFor(context, genre) }
            .onFailure { Log.e("Api", "getCategoryPlaylists failed", it) }
            .getOrNull()
        when {
            page != null -> emit(Response.Success(page))
            BrowseTileImages.cachedPage(genre) == null -> emit(Response.Error("Spotify catalog unavailable"))
        }
    }

    suspend fun getArtistSongs(artistName: String): Flow<Response<List<SongsModel>>> = artistSongs(context, artistName)

    suspend fun getArtistOverview(
        artistName: String,
        knownArtistId: String = "",
    ): Flow<Response<ArtistOverviewModel>> = artistOverview(context, artistName, knownArtistId)

    /** The songs of the album named [albumName] (by [artist]); see [getAlbumPage]. */
    suspend fun getAlbumSongs(albumName: String, artist: String = ""): Flow<Response<List<SongsModel>>> =
        getAlbumPage(albumName, artist).map { response ->
            when (response) {
                is Response.Success -> Response.Success(response.data.songs)
                is Response.Error -> Response.Error(response.error)
                is Response.Loading -> Response.Loading()
            }
        }

    /**
     * The album named [albumName] (by [artist]): its songs and the details the album page shows
     * around them, the release date, kind of release, label and copyright lines. The release [id]
     * is read with one album request; without an id the album is found by a catalog search first.
     * In place of an id the address of one of the album's songs ([AlbumPageCache.songOf]) can be
     * given: the song names its release, where the name can stand for several.
     */
    suspend fun getAlbumPage(albumName: String, artist: String = "", id: String = ""): Flow<Response<AlbumPage>> =
        albumPage(context, albumName, artist, id)

    /**
     * The Canvas video URL of a track, or null when the track has none. Answers, including a
     * confirmed absence, are kept in [CanvasUrlCache.shared]. A failed lookup throws
     * [IOException] and is not kept, so the next lookup asks again. A Canvas that is a
     * still picture rather than a video counts as none ([CanvasUrlCache.isVideo]).
     */
    suspend fun getCanvasUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        return CanvasUrlCache.shared.lookup(trackId) {
            if (!SpotifyTokenProvider.ensureToken(context)) {
                throw IOException("canvas($trackId): no access token")
            }
            Spotify.canvasUrl(trackId)?.takeIf { CanvasUrlCache.isVideo(it) }
        }
    }
}
