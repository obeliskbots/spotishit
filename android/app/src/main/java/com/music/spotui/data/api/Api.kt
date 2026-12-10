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
import android.os.SystemClock
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.ConfirmedLikeRules
import com.music.spotui.data.preferences.ConfirmedLikeStore
import com.music.spotui.data.preferences.reconcileLikedSongIds
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.stream.PlaybackOfflineNetwork
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.update.NetworkNotice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Reads the Spotify web endpoints used by the app and keeps a per-account copy
 * of the home, library and search data in [FeedSnapshotCache].
 *
 * Every list that belongs to the signed-in account is cached by the SHA-256
 * hash of the `sp_dc` cookie, so switching accounts never shows the previous
 * account's data. Reads emit the in-memory copy first, then a snapshot from
 * disk, and finally a refreshed response when the network is available. An
 * offline snapshot replaces the whole flow while the device has no usable
 * connection (see offlineFlow).
 */
class Api @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private fun stableId(key: String): Int = key.hashCode() and 0x7fffffff

    /**
     * Persistent per-account snapshot of the home feed and library. It is
     * shared with the service layer so that cached rows can be read without a
     * network request.
     */
    val feedCache: FeedSnapshotCache by lazy { HomeCache.persistent(context) }

    /** Returns the snapshot key of the signed-in account, or an empty string. */
    fun accountCacheKey(): String = HomeCache.accountCacheKey(context)

    /**
     * While the device has no usable internet connection, answers a catalog request from the
     * saved snapshots instead of the network, so Home, Library and saved lists stay usable.
     * Returns null when the device is online, or for the Downloads list, which is always local.
     * The snapshot calls are direct so the release shrinker keeps every method they need.
     */
    private fun <T> offlineFlow(name: String, id: String? = null): Flow<T>? {
        PlaybackOfflineNetwork.install(context)
        if (!PlaybackOfflineNetwork.offline() || id == HomeCache.DOWNLOADS_ID) return null
        return flow {
            @Suppress("UNCHECKED_CAST")
            emit(offlineValue(name, id) as T)
        }.flowOn(Dispatchers.IO)
    }

    /** The saved answer for [name], in the shape the matching online request emits. */
    private fun offlineValue(name: String, id: String?): Any {
        val response: Response<Any> = try {
            val key = accountCacheKey()
            val data: Any? = when (name) {
                "searchTracks" -> searchDownloaded(getDownloadedSongs(context), id.orEmpty())
                "getHomeFeed" -> HomeCache.home ?: feedCache.home(key)
                "getLibrary" -> withLibraryShortcuts(feedCache.library(key).orEmpty())
                "getAlbums" -> feedCache.albums(key)
                "getArtists" -> feedCache.artists(key)
                "getFollowedArtists" -> feedCache.followedArtists(key)
                "getAccount" -> feedCache.account(key)
                "getLikedSongs" -> HomeCache.likedSongs ?: feedCache.likedSongs(key)
                "getPlaylistSongs" -> id?.let { feedCache.playlistSongs(key, it) }
                "getPlaylist" -> id?.let { feedCache.playlist(key, it) }
                else -> null
            }
            if (data == null) Response.Error("Not saved offline yet. Connect once to load this page.")
            else Response.Success(data)
        } catch (t: Throwable) {
            Log.e("Api", "offline snapshot for $name failed", t)
            Response.Error("Saved library couldn't be opened. Your downloads are still available.")
        }
        // The followed-artists request emits the bare list rather than a Response.
        if (name == "getFollowedArtists") return (response as? Response.Success)?.data ?: emptyList<ArtistsModel>()
        return response
    }

    /** Saved songs whose title, artist or album contain every word of [query], ignoring accents and case. */
    private fun searchDownloaded(songs: List<SongsModel>, query: String): List<SongsModel> {
        fun normalize(text: String?): String =
            java.text.Normalizer.normalize(text.orEmpty(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").trim().lowercase(java.util.Locale.ROOT)
        val words = normalize(query).split(Regex("\\s+"))
        return songs.filter { song ->
            val text = normalize("${song.title} ${song.singer} ${song.album}")
            words.all { text.contains(it) }
        }
    }

    private suspend fun <T> catalogRequest(request: suspend () -> Result<T>): Result<T> {
        if (NetworkNotice.isOffline(context)) return Result.failure(java.io.IOException("Internet unavailable"))
        val started = SystemClock.elapsedRealtime()
        val timeoutMs = if (NetworkNotice.isPoorOrOffline(context)) 5_000L else 10_000L
        val result = withTimeoutOrNull(timeoutMs) { request() }
        if (result == null) {
            NetworkNotice.recordTimeout("library")
            return Result.failure(SocketTimeoutException("The connection took too long"))
        }
        val elapsed = SystemClock.elapsedRealtime() - started
        if (result.isSuccess) {
            if (elapsed >= com.music.spotui.update.NetworkQualityEngine.DEFAULT_SLOW_FIRST_BYTE_MS) {
                NetworkNotice.recordSlowFirstBytes("library", elapsed)
            } else if (elapsed < com.music.spotui.update.NetworkQualityEngine.DEFAULT_HEALTHY_TRANSFER_MS) {
                NetworkNotice.recordHealthyTransfer("library", elapsed)
            }
        }
        return result
    }

    /**
     * Process-wide in-memory copy of the account data, plus the persistent
     * snapshot helpers that [Api] and the profile header share.
     */
    companion object HomeCache {
        const val LIKED_SONGS_ID = "liked-songs"
        const val DOWNLOADS_ID = "downloaded-offline"
        const val LIST_FRESHNESS_WINDOW_MS = 120_000L
        private const val PLAYLIST_FULL_REFRESH_MS = 30 * 60_000L
        private const val LIKED_CHECKPOINT_PAGES = 8
        private val libraryRefresh = LibraryRefresh<List<LibraryEntry>>()
        private val followedArtistsRefresh = LibraryRefresh<List<ArtistsModel>>()
        private val accountRefresh = LibraryRefresh<AccountModel>()

        internal fun canProbePlaylist(nowMs: Long, fullyRefreshedAtMs: Long): Boolean =
            fullyRefreshedAtMs > 0L && nowMs - fullyRefreshedAtMs in 0 until PLAYLIST_FULL_REFRESH_MS

        @Volatile
        var albums: List<AlbumsModel>? = null

        @Volatile
        var artists: List<ArtistsModel>? = null

        @Volatile
        var home: HomeFeedModel? = null

        @Volatile
        var library: List<LibraryEntry>? = null

        @Volatile
        var account: AccountModel? = null

        @Volatile
        var likedSongs: List<SongsModel>? = null

        val playlists = java.util.concurrent.ConcurrentHashMap<String, AlbumsModel>()
        val playlistSongs = java.util.concurrent.ConcurrentHashMap<String, List<SongsModel>>()

        fun playlistCover(id: String): String =
            home?.sections.orEmpty().asSequence().flatMap { it.items.asSequence() }
                .filterIsInstance<HomeItem.Playlist>()
                .firstOrNull { it.id == id && it.imageUrl.isNotBlank() }?.imageUrl
                ?: library?.firstOrNull { it.isPlaylist && it.spotifyId == id && it.coverUri.isNotBlank() }?.coverUri
                .orEmpty()

        @Volatile
        private var persistentCache: FeedSnapshotCache? = null

        /** Returns the two shortcuts that head every library list. */
        fun defaultLibraryEntries(): List<LibraryEntry> = listOf(
            LibraryEntry(
                spotifyId = LIKED_SONGS_ID,
                name = "Liked Songs",
                subtitle = "Playlist • Liked songs",
                coverUri = "https://misc.scdn.co/liked-songs/liked-songs-640.png",
                isPlaylist = true,
            ),
            LibraryEntry(
                spotifyId = DOWNLOADS_ID,
                name = "Downloaded",
                subtitle = "Available offline",
                coverUri = "",
                isPlaylist = true,
            ),
        )

        private fun persistent(context: Context): FeedSnapshotCache {
            persistentCache?.let { return it }
            synchronized(this) {
                persistentCache?.let { return it }
                val created = FeedSnapshotCache(
                    java.io.File(context.applicationContext.filesDir, "feed_snapshot"),
                )
                persistentCache = created
                return created
            }
        }

        /** Restores the last account snapshot into memory. */
        fun hydrate(context: Context) {
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            val cache = persistent(context)
            home = cache.home(key)
            albums = cache.albums(key)
            artists = cache.artists(key)
            library = cache.library(key)
            account = cache.account(key)
            likedSongs = cache.likedSongs(key)
        }

        /** Clears every in-memory value and the on-disk snapshot. */
        fun clear() {
            libraryRefresh.invalidate()
            followedArtistsRefresh.invalidate()
            accountRefresh.invalidate()
            albums = null
            artists = null
            home = null
            library = null
            account = null
            likedSongs = null
            playlists.clear()
            playlistSongs.clear()
            persistentCache?.clear()
        }

        /** Marks the cached Liked Songs snapshot as needing a background staleness check on next open. */
        fun invalidateLikedSongs(context: Context) {
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            persistent(context).invalidateLikedSongs(key)
        }

        /** Marks the cached playlist snapshot as needing a background staleness check on next open. */
        fun invalidatePlaylist(context: Context, playlistId: String) {
            if (playlistId.isBlank()) return
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            persistent(context).invalidatePlaylist(key, playlistId)
        }

        /** Removes a track from the in-memory and on-disk playlist snapshot immediately after a confirmed removal. */
        fun removeTrackFromPlaylistSnapshot(context: Context, playlistId: String, trackId: String) {
            if (playlistId.isBlank() || trackId.isBlank()) return
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            val cache = persistent(context)
            val current = playlistSongs[playlistId] ?: cache.playlistSongs(key, playlistId)
            if (current != null) {
                val remaining = current.filterNot { it.spotifyTrackId == trackId }
                playlistSongs[playlistId] = remaining
                cache.savePlaylistSongs(key, playlistId, remaining)
            }
            cache.invalidatePlaylist(key, playlistId)
        }

        /** Saves the account header for [context] and the current snapshot key. */
        fun saveAccount(context: Context, value: AccountModel) {
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            account = value
            persistent(context).saveAccount(key, value)
        }

        /** Clears memory and the snapshot of [context]. */
        fun clear(context: Context) {
            clear()
            persistent(context).clear()
        }

        /**
         * Removes [songId] from the cached Liked Songs snapshot of [accountKey]. Used
         * when Spotify has confirmed a removal, so that the snapshot no longer shows it.
         */
        internal fun removeLikedFromSnapshot(context: Context, accountKey: String, songId: String) {
            val cache = persistent(context)
            val cached = likedSongs ?: cache.likedSongs(accountKey) ?: return
            val remaining = cached.filterNot { it.id.toString() == songId }
            likedSongs = remaining
            if (remaining.size != cached.size) {
                cache.saveLikedSongs(accountKey, remaining)
            }
            cache.invalidateLikedSongs(accountKey)
        }

        internal fun accountCacheKey(context: Context): String {
            val spDc = SpotifySession.spDc(context)
            if (spDc.isBlank()) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(spDc.toByteArray(Charsets.UTF_8))
            val raw = digest.joinToString("") { byte -> String.format("%02x", byte) }
            return com.music.spotui.stream.Lang.scope(raw)
        }
    }

    /** A playlist row as a track, carrying the time it was added to the playlist. Null for rows without a track. */
    private fun SpotifyPlaylistTrack.toPlaylistSong(): SongsModel? =
        track?.toSongModel()?.copy(addedAt = isoToEpochMillis(addedAt))

    /**
     * Parses an ISO-8601 timestamp into epoch milliseconds. Returns null when it is missing,
     * unreadable, or the Unix epoch itself, which Spotify uses for generated playlists whose
     * tracks have no real add date.
     */
    private fun isoToEpochMillis(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return runCatching { java.time.Instant.parse(value).toEpochMilli() }.getOrNull()
            ?.takeIf { it > 0L }
    }

    private fun SpotifyTrack.toSongModel(): SongsModel {
        val singer = artists.joinToString(", ") { it.name }
        val cover = album?.images?.firstOrNull()?.url ?: ""
        return SongsModel(
            id = stableId("track:$id"),
            title = name.take(128),
            album = album?.name ?: "",
            singer = singer,
            coverUri = cover,
            url = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(id, name, singer),
            spotifyTrackId = id,
            explicit = explicit,
            durationMs = durationMs,
            spotifyPlayable = isPlayable,
        )
    }

    private fun SpotifyAlbum.toAlbumModel(): AlbumsModel = AlbumsModel(
        id = stableId("album:$id"),
        artists = artists.joinToString(", ") { it.name },
        coverUri = images.firstOrNull()?.url ?: "",
        name = name,
        time = releaseDate ?: "",
        type = albumType.orEmpty(),
    )

    private fun SpotifyArtist.toArtistModel(): ArtistsModel = ArtistsModel(
        name = name,
        coverUri = images.firstOrNull()?.url ?: "",
        id = id,
    )

    suspend fun getAlbums(): Flow<Response<List<AlbumsModel>>> {
        offlineFlow<Response<List<AlbumsModel>>>("getAlbums")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.albums ?: feedCache.albums(accountKey)?.also { HomeCache.albums = it }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) {
                if (cached == null) {
                    emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                }
                return@flow
            }
            Spotify.newReleases(limit = 20).fold(
                onSuccess = { resp ->
                    val list = resp.albums?.items.orEmpty().map { it.toAlbumModel() }
                    HomeCache.albums = list
                    feedCache.saveAlbums(accountKey, list)
                    emit(Response.Success(list))
                },
                onFailure = {
                    Log.e("Api", "getAlbums failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    suspend fun getFollowedArtists(force: Boolean = false): Flow<List<ArtistsModel>> {
        offlineFlow<List<ArtistsModel>>("getFollowedArtists")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = feedCache.followedArtists(accountKey)
            emit(cached.orEmpty())
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            val models = followedArtistsRefresh.load(accountKey, force, { feedCache.saveFollowedArtists(accountKey, it) }) {
                if (accountKey != accountCacheKey() || !SpotifyTokenProvider.ensureToken(context)) return@load null
                fetchAllPagesResult { offset -> catalogRequest { Spotify.myArtists(limit = 50, offset = offset) } }
                    .onFailure { Log.e("Api", "getFollowedArtists failed; keeping cached data", it) }
                    .getOrNull()?.takeIf { accountKey == accountCacheKey() }?.map { it.toArtistModel() }
            }
            if (models != null && models != cached && accountKey == accountCacheKey()) emit(models)
        }
    }

    suspend fun getArtists(): Flow<Response<List<ArtistsModel>>> {
        offlineFlow<Response<List<ArtistsModel>>>("getArtists")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.artists ?: feedCache.artists(accountKey)?.also { HomeCache.artists = it }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (!SpotifyTokenProvider.ensureToken(context)) {
                if (cached == null) {
                    emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                }
                return@flow
            }
            Spotify.topArtists(limit = 20).fold(
                onSuccess = { paging ->
                    val list = paging.items.map { it.toArtistModel() }
                    HomeCache.artists = list
                    feedCache.saveArtists(accountKey, list)
                    emit(Response.Success(list))
                },
                onFailure = {
                    Log.e("Api", "getArtists failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    suspend fun getSongs(): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
            return@flow
        }
        Spotify.topTracks(limit = 50).fold(
            onSuccess = { paging -> emit(Response.Success(paging.items.map { it.toSongModel() })) },
            onFailure = {
                Log.e("Api", "getSongs failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getHomeFeed(): Flow<Response<HomeFeedModel>> {
        offlineFlow<Response<HomeFeedModel>>("getHomeFeed")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.home ?: feedCache.home(accountKey)?.also { HomeCache.home = it }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) {
                if (cached == null) {
                    emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                }
                return@flow
            }
            catalogRequest { Spotify.home(sectionItemsLimit = 20) }.fold(
                onSuccess = { feed ->
                    val sections = feed.sections.mapNotNull { section ->
                        val items = section.items
                            .distinctBy { it.uri }
                            .mapNotNull { it.toHomeItem() }
                            .distinctBy { it::class.simpleName + "|" + it.name.lowercase() }
                        if (items.isEmpty()) null
                        else HomeSection(title = section.title ?: "", items = items)
                    }.distinctBy { it.title.lowercase().ifBlank { it.hashCode().toString() } }
                    val model = HomeFeedModel(greeting = feed.greeting ?: "", sections = sections)
                    HomeCache.home = model
                    feedCache.saveHome(accountKey, model)
                    emit(Response.Success(model))
                },
                onFailure = {
                    Log.e("Api", "getHomeFeed failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    private fun com.metrolist.spotify.models.SpotifyHomeFeedItem.toHomeItem(): HomeItem? = when (this) {
        is com.metrolist.spotify.models.SpotifyHomeFeedItem.Album -> HomeItem.Album(
            name = name,
            imageUrl = imageUrl ?: "",
            subtitle = artists.joinToString(", ") { it.name }.ifBlank { "Album" },
            artists = artists.joinToString(", ") { it.name },
        )
        is com.metrolist.spotify.models.SpotifyHomeFeedItem.Artist -> HomeItem.Artist(
            name = name,
            imageUrl = imageUrl ?: "",
            id = id,
        )
        is com.metrolist.spotify.models.SpotifyHomeFeedItem.Playlist -> HomeItem.Playlist(
            name = name,
            imageUrl = imageUrl ?: "",
            subtitle = (madeForUsername ?: ownerName)?.let { "Playlist • $it" } ?: "Playlist",
            id = id,
        )
    }

    suspend fun searchTracks(query: String): Flow<Response<List<SongsModel>>> {
        offlineFlow<Response<List<SongsModel>>>("searchTracks", query)?.let { return it }
        return flow {
            emit(Response.Loading())
            if (query.isBlank()) {
                emit(Response.Success(emptyList()))
                return@flow
            }
            if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
                emit(Response.Error("Spotify catalog unavailable"))
                return@flow
            }
            Spotify.search(query, types = listOf("track"), limit = 30).fold(
                onSuccess = { res -> emit(Response.Success(res.tracks?.items.orEmpty().map { it.toSongModel() })) },
                onFailure = {
                    Log.e("Api", "searchTracks failed", it)
                    emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    suspend fun searchEverything(query: String): Flow<Response<SearchResults>> = flow {
        if (query.isBlank()) {
            emit(Response.Success(SearchResults()))
            return@flow
        }
        if (NetworkNotice.isOffline(context)) {
            val words = query.trim().split(Regex("\\s+"))
            val saved = getDownloadedSongs(context).filter { song ->
                val text = "${song.title} ${song.singer} ${song.album}"
                words.all { text.contains(it, ignoreCase = true) }
            }
            emit(Response.Success(SearchResults(songs = saved)))
            return@flow
        }
        val podcastLookupAt = SystemClock.elapsedRealtime() + 350L
        emit(Response.Loading())
        if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensurePublicCatalogToken(context) } != true) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        catalogRequest { Spotify.search(query, types = listOf("track", "album", "artist"), limit = 20) }.fold(
            onSuccess = { res ->
                // Songs, albums and artists are shown at once; the podcast search runs on a
                // separately rate-limited endpoint and is added when it answers.
                val music = SearchResults(
                    songs = res.tracks?.items.orEmpty().map { it.toSongModel() },
                    albums = res.albums?.items.orEmpty().map { it.toAlbumModel() },
                    artists = res.artists?.items.orEmpty().map { it.toArtistModel() },
                )
                emit(Response.Success(music))
                delay((podcastLookupAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                if (NetworkNotice.isPoorOrOffline(context)) return@fold
                val podcasts = catalogRequest { Spotify.searchPodcasts(query, limit = 12) }
                    .onFailure { Log.e("Api", "searchPodcasts FAILED: ${it.message}", it) }
                    .getOrNull()
                Log.d(
                    "Api",
                    "podcasts: shows=${podcasts?.shows?.items?.size ?: -1} episodes=${podcasts?.episodes?.items?.size ?: -1}",
                )
                if (podcasts != null) {
                    emit(
                        Response.Success(
                            music.copy(
                                shows = podcasts.shows?.items.orEmpty().map { it.toPodcastModel() },
                                episodes = podcasts.episodes?.items.orEmpty().map { it.toEpisodeSongModel(null) },
                            ),
                        ),
                    )
                }
            },
            onFailure = {
                Log.e("Api", "searchEverything failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getShowEpisodes(showId: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        val show = Spotify.show(showId).getOrNull()
        Spotify.showEpisodes(showId, limit = 50).fold(
            onSuccess = { paging ->
                emit(Response.Success(paging.items.map { it.toEpisodeSongModel(show?.name) }))
            },
            onFailure = {
                Log.e("Api", "getShowEpisodes failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getShow(showId: String): PodcastModel? {
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return null
        return Spotify.show(showId).getOrNull()?.toPodcastModel()
    }

    private fun com.metrolist.spotify.models.SpotifyShow.toPodcastModel() = PodcastModel(
        id = id,
        name = name,
        publisher = publisher,
        coverUri = images.firstOrNull()?.url ?: "",
    )

    private fun com.metrolist.spotify.models.SpotifyEpisode.toEpisodeSongModel(showName: String?): SongsModel {
        val subtitle = show?.name ?: showName ?: "Podcast"
        return SongsModel(
            id = stableId("episode:$id"),
            title = name,
            album = subtitle,
            singer = subtitle,
            coverUri = images.firstOrNull()?.url ?: (show?.images?.firstOrNull()?.url ?: ""),
            url = "episode:$id",
        )
    }

    suspend fun getRecommendations(seedTrackIds: List<String>): List<SongsModel> {
        if (NetworkNotice.isPoorOrOffline(context)) return emptyList()
        val seeds = seedTrackIds.filter { it.isNotBlank() }.distinct()
        if (seeds.isEmpty()) return emptyList()
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return emptyList()
        val seedId = seeds.last()
        Spotify.trackRadio(seedId).getOrNull()
            ?.filter { it.id != seedId }
            ?.takeIf { it.isNotEmpty() }
            ?.let { radio -> return radio.map { it.toSongModel() } }
        Log.w("Api", "track radio empty — trying native recommender")
        Spotify.recommendedTracks(seedId).getOrNull()?.takeIf { it.isNotEmpty() }?.let { native ->
            return native.map { it.toSongModel() }
        }
        Log.w("Api", "native recommender empty — trying artist radio")
        val seedTrack = Spotify.track(seedId).getOrNull()
            ?: return emptyList<SongsModel>().also { Log.w("Api", "getRecommendations: seed track unresolved") }

        artistRadio(seedTrack).takeIf { it.isNotEmpty() }?.let { radio ->
            return radio.map { it.toSongModel() }
        }

        Log.w("Api", "artist radio empty — falling back to heuristic engine")
        return com.music.spotui.data.recommendation.SpotifyRecommendationEngine
            .getRecommendations(seedTrack, limit = 25)
            .map { it.toSongModel() }
            .ifEmpty { emptyList<SongsModel>().also { Log.w("Api", "getRecommendations returned no tracks") } }
    }

    private suspend fun artistRadio(seedTrack: SpotifyTrack): List<SpotifyTrack> {
        val seedArtistId = seedTrack.artists.firstOrNull()?.id ?: return emptyList()
        val out = mutableListOf<SpotifyTrack>()
        val seen = mutableSetOf(seedTrack.id)
        fun add(tracks: List<SpotifyTrack>?, cap: Int) {
            tracks.orEmpty().asSequence()
                .filter { it.id.isNotEmpty() && seen.add(it.id) }
                .take(cap)
                .forEach { out.add(it) }
        }
        add(Spotify.artistTopTracks(seedArtistId).getOrNull()?.tracks, cap = 10)
        Spotify.artistRelatedArtists(seedArtistId).getOrNull().orEmpty().take(6).forEach { related ->
            related.id.takeIf { it.isNotEmpty() }?.let { rid ->
                add(Spotify.artistTopTracks(rid).getOrNull()?.tracks, cap = 5)
            }
        }
        return out.shuffled().take(30)
    }

    suspend fun getCategoryPlaylists(genre: String): Flow<Response<List<LibraryEntry>>> = flow {
        emit(Response.Loading())
        if (genre.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        Spotify.search(genre, types = listOf("playlist"), limit = 24).fold(
            onSuccess = { res ->
                emit(
                    Response.Success(
                        res.playlists?.items.orEmpty().map { p ->
                            LibraryEntry(
                                spotifyId = p.id,
                                name = p.name,
                                subtitle = "Playlist" + (p.owner?.displayName?.let { " • $it" } ?: ""),
                                coverUri = p.images.firstOrNull()?.url ?: "",
                                isPlaylist = true,
                            )
                        },
                    ),
                )
            },
            onFailure = {
                Log.e("Api", "getCategoryPlaylists failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getArtistSongs(artistName: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (artistName.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        val artist = Spotify.search(artistName, types = listOf("artist"), limit = 1).getOrNull()
            ?.artists?.items?.firstOrNull()
        val artistId = artist?.id
        if (artistId.isNullOrBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        val artistCover = artist.images.firstOrNull()?.url ?: ""
        Spotify.artistTopTracks(artistId).fold(
            onSuccess = { resp ->
                emit(
                    Response.Success(
                        resp.tracks.map { track ->
                            val song = track.toSongModel()
                            if (song.coverUri.isBlank()) song.copy(coverUri = artistCover) else song
                        },
                    ),
                )
            },
            onFailure = {
                Log.e("Api", "getArtistSongs failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getArtistOverview(
        artistName: String,
        knownArtistId: String = "",
    ): Flow<Response<ArtistOverviewModel>> = flow {
        emit(Response.Loading())
        if (artistName.isBlank() && knownArtistId.isBlank()) {
            emit(Response.Success(ArtistOverviewModel(name = artistName)))
            return@flow
        }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        val artist = if (knownArtistId.isBlank()) {
            val hits = Spotify.search(artistName, types = listOf("artist"), limit = 5).getOrNull()
                ?.artists?.items.orEmpty()
            hits.firstOrNull { it.name.equals(artistName, ignoreCase = true) } ?: hits.firstOrNull()
        } else {
            null
        }
        val artistId = knownArtistId.ifBlank { artist?.id.orEmpty() }
        if (artistId.isBlank()) {
            emit(Response.Error("Artist not found"))
            return@flow
        }
        val searchCover = artist?.images?.firstOrNull()?.url ?: ""
        Spotify.artistOverview(artistId).fold(
            onSuccess = { o ->
                val avatar = o.avatarImages.firstOrNull()?.url?.ifBlank { null } ?: searchCover
                val header = o.headerImages.firstOrNull()?.url?.ifBlank { null } ?: avatar
                emit(
                    Response.Success(
                        ArtistOverviewModel(
                            id = o.id,
                            name = o.name.ifBlank { artistName },
                            verified = o.verified,
                            monthlyListeners = o.monthlyListeners,
                            biography = o.biography,
                            headerImage = header,
                            avatarImage = avatar,
                            topTracks = o.topTracks.map { t ->
                                val song = t.track.toSongModel()
                                ArtistTrackUi(
                                    song = if (song.coverUri.isBlank()) song.copy(coverUri = avatar) else song,
                                    playcount = t.playcount,
                                )
                            },
                            popularReleases = o.popularReleases.map { it.toAlbumModel() },
                            appearsOn = o.appearsOn.map { it.toAlbumModel() },
                            relatedArtists = o.relatedArtists.map { it.toArtistModel() },
                        ),
                    ),
                )
            },
            onFailure = {
                Log.e("Api", "getArtistOverview failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getAlbumSongs(albumName: String, artist: String = ""): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (albumName.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
            emit(Response.Error("Spotify catalog unavailable"))
            return@flow
        }
        val candidates = Spotify.search(
            if (artist.isBlank()) albumName else "$albumName $artist",
            types = listOf("album"),
            limit = 10,
        ).getOrNull()?.albums?.items.orEmpty()
        val albumId = pickAlbum(candidates, albumName, artist)?.id
        if (albumId.isNullOrBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        Spotify.album(albumId).fold(
            onSuccess = { full -> emit(Response.Success(full.tracks?.items.orEmpty().map { it.toSongModel() })) },
            onFailure = {
                Log.e("Api", "getAlbumSongs failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    suspend fun getPlaylistSongs(playlistId: String): Flow<Response<List<SongsModel>>> {
        offlineFlow<Response<List<SongsModel>>>("getPlaylistSongs", playlistId)?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.playlistSongs[playlistId]
                ?: feedCache.playlistSongs(accountKey, playlistId)?.also { HomeCache.playlistSongs[playlistId] = it }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (playlistId.isBlank()) {
                emit(Response.Success(emptyList()))
                return@flow
            }
            val now = System.currentTimeMillis()
            val lastUpdated = feedCache.playlistUpdatedAtMs(accountKey, playlistId)
            val canProbe = canProbePlaylist(now, feedCache.playlistFullyRefreshedAtMs(accountKey, playlistId))
            val staleDurations = cached?.any { it.durationMs <= 0 && it.spotifyTrackId.isNotBlank() } == true
            if (cached != null && canProbe && !staleDurations && lastUpdated > 0L && (now - lastUpdated) in 0..HomeCache.LIST_FRESHNESS_WINDOW_MS) {
                Log.i("SpotishitCache", "playlistSongs($playlistId) revisit within freshness window (${now - lastUpdated}ms): cache=hit items=${cached.size} pageFetches=0")
                return@flow
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensurePublicCatalogToken(context) } != true) {
                if (cached == null) {
                    emit(Response.Error("Spotify catalog unavailable"))
                }
                return@flow
            }
            if (cached != null && canProbe && !staleDurations) {
                val probe = catalogRequest { Spotify.playlistTracks(playlistId, limit = 1, offset = 0) }.getOrNull()
                    ?: return@flow
                if (probe != null) {
                    val head = probe.items.firstOrNull()
                    val probeSig = "${probe.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                    val cachedSig = feedCache.playlistSignature(accountKey, playlistId)
                    if (cached.size == probe.total && probeSig == cachedSig) {
                        feedCache.savePlaylistMeta(accountKey, playlistId, System.currentTimeMillis(), probeSig, false)
                        Log.i("SpotishitCache", "playlistSongs($playlistId) background probe unchanged (sig=$probeSig): cache=hit items=${cached.size} pageFetches=0")
                        return@flow
                    }
                }
            }
            catalogRequest { Spotify.playlistTracks(playlistId, limit = 100) }.fold(
                onSuccess = { first ->
                    var pageFetches = 1
                    val songs = first.items.mapNotNull { it.toPlaylistSong() }.toMutableList()
                    var offset = first.items.size
                    while (offset < first.total) {
                        if (cached == null) {
                            val partial = songs.toList()
                            HomeCache.playlistSongs[playlistId] = partial
                            feedCache.savePlaylistSongs(accountKey, playlistId, partial)
                            emit(Response.Success(partial))
                        }
                        if (offset == 0 || NetworkNotice.isPoorOrOffline(context)) return@fold
                        val page = catalogRequest { Spotify.playlistTracks(playlistId, limit = 100, offset = offset) }.getOrNull()
                        if (page == null || page.items.isEmpty()) return@fold
                        pageFetches++
                        songs += page.items.mapNotNull { it.toPlaylistSong() }
                        offset += page.items.size
                    }
                    val finalSongs = songs.toList()
                    HomeCache.playlistSongs[playlistId] = finalSongs
                    feedCache.savePlaylistSongs(accountKey, playlistId, finalSongs)
                    val head = first.items.firstOrNull()
                    val newSig = "${first.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                    feedCache.savePlaylistMeta(accountKey, playlistId, System.currentTimeMillis(), newSig, true)
                    emit(Response.Success(finalSongs))
                    Log.i("SpotishitCache", "playlistSongs($playlistId) refreshed: cache=${if (cached != null) "stale" else "miss"} items=${finalSongs.size} pageFetches=$pageFetches sig=$newSig")
                },
                onFailure = {
                    Log.e("Api", "getPlaylistSongs failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    private suspend fun <T> fetchAllPagesResult(
        fetch: suspend (offset: Int) -> Result<SpotifyPaging<T>>,
    ): Result<List<T>> {
        val first: SpotifyPaging<T> = try {
            fetch(0).getOrThrow()
        } catch (error: Throwable) {
            return Result.failure(error)
        }
        if (first.total > 0 && pageConsumedSize(first) == 0) {
            return Result.failure(IllegalStateException("Spotify returned an incomplete first page"))
        }
        val items = first.items.toMutableList()
        var offset = pageNextOffset(first)
        while (offset < first.total) {
            val page: SpotifyPaging<T> = try {
                fetch(offset).getOrThrow()
            } catch (error: Throwable) {
                return Result.failure(error)
            }
            val next = pageNextOffset(page)
            if (pageConsumedSize(page) == 0 || next <= offset) {
                return Result.failure(
                    IllegalStateException("Spotify returned an incomplete page at offset $offset"),
                )
            }
            items += page.items
            offset = next
        }
        return Result.success(items)
    }

    private fun pageConsumedSize(paging: SpotifyPaging<*>): Int =
        paging.consumedCount.takeIf { it > 0 } ?: paging.items.size

    private fun pageNextOffset(paging: SpotifyPaging<*>): Int =
        paging.offset + pageConsumedSize(paging)

    private fun libraryShortcuts(): List<LibraryEntry> = HomeCache.defaultLibraryEntries()

    /**
     * Puts the two local shortcuts at the head of [entries], dropping any rows
     * that use the same ids so the list never shows duplicates.
     */
    fun withLibraryShortcuts(entries: List<LibraryEntry>): List<LibraryEntry> {
        val shortcuts = setOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID)
        return libraryShortcuts() + entries.filterNot { it.spotifyId in shortcuts }
    }

    suspend fun getLibrary(force: Boolean = false): Flow<Response<List<LibraryEntry>>> {
        offlineFlow<Response<List<LibraryEntry>>>("getLibrary")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = feedCache.library(accountKey)
            val visibleCached = withLibraryShortcuts(cached.orEmpty())
            HomeCache.library = visibleCached
            emit(Response.Success(visibleCached))
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            val merged = libraryRefresh.load(accountKey, force, { entries ->
                HomeCache.library = entries
                feedCache.saveLibrary(accountKey, entries)
            }) { fetchLibrary(accountKey) }
            if (merged != null && merged != visibleCached && accountKey == accountCacheKey()) {
                emit(Response.Success(merged))
            }
        }
    }

    private suspend fun fetchLibrary(accountKey: String): List<LibraryEntry>? {
        if (accountKey != accountCacheKey()) return null
        if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) return null

        val albumPages = fetchAllPagesResult { offset -> catalogRequest { Spotify.myAlbums(limit = 50, offset = offset) } }
            .getOrElse {
                Log.e("Api", "getLibrary album refresh incomplete", it)
                return null
            }
        if (accountKey != accountCacheKey()) return null
        val playlistPages = fetchAllPagesResult { offset -> catalogRequest { Spotify.myPlaylists(limit = 50, offset = offset) } }
            .getOrElse {
                Log.e("Api", "getLibrary playlist refresh incomplete", it)
                return null
            }
        if (accountKey != accountCacheKey()) return null
        val albums = albumPages.map { album ->
            LibraryEntry(
                spotifyId = album.id,
                name = album.name,
                subtitle = "Album • " + album.artists.joinToString(", ") { it.name },
                coverUri = album.images.firstOrNull()?.url ?: "",
                isPlaylist = false,
                artists = album.artists.joinToString(", ") { it.name },
            )
        }
        val playlists = playlistPages.map { playlist ->
            LibraryEntry(
                spotifyId = playlist.id,
                name = playlist.name,
                subtitle = "Playlist" + (playlist.owner?.displayName?.let { " • $it" } ?: ""),
                coverUri = playlist.images.firstOrNull()?.url ?: "",
                isPlaylist = true,
            )
        }
        return withLibraryShortcuts(playlists + albums)
    }

    suspend fun getCanvasUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        CanvasCache.map[trackId]?.let { return it.value }
        if (!SpotifyTokenProvider.ensureToken(context)) return null
        val url = runCatching { Spotify.canvasUrl(trackId) }.getOrNull()
        CanvasCache.map[trackId] = CanvasCache.Entry(url)
        return url
    }

    private object CanvasCache {
        class Entry(val value: String?)
        val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    }

    /**
     * The Liked Songs list of the signed-in account. The cached snapshot is emitted
     * first, with confirmed removals applied, then each library page as it arrives.
     * Like changes that Spotify has confirmed (see [ConfirmedLikeStore]) are applied to
     * every emission, so an older snapshot or page cannot bring back a song whose
     * removal was confirmed. When every
     * page has arrived, the liked preference is reconciled with the list.
     */
    suspend fun getLikedSongs(): Flow<Response<List<SongsModel>>> {
        offlineFlow<Response<List<SongsModel>>>("getLikedSongs")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.likedSongs
                ?: feedCache.likedSongs(accountKey)?.also { HomeCache.likedSongs = it }
            if (cached != null) {
                emit(Response.Success(applyConfirmedCached(cached, accountKey)))
            } else {
                emit(Response.Loading())
            }
            val now = System.currentTimeMillis()
            val lastUpdated = feedCache.likedSongsUpdatedAtMs(accountKey)
            val staleDurations = cached?.any { it.durationMs <= 0 && it.spotifyTrackId.isNotBlank() } == true
            if (cached != null && !staleDurations && lastUpdated > 0L && (now - lastUpdated) in 0..HomeCache.LIST_FRESHNESS_WINDOW_MS) {
                Log.i("SpotishitCache", "likedSongs revisit within freshness window (${now - lastUpdated}ms): cache=hit items=${cached.size} pageFetches=0")
                return@flow
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) {
                if (cached == null) emit(Response.Error("Spotify not authenticated"))
                return@flow
            }
            if (cached != null && !staleDurations) {
                val probe = catalogRequest { Spotify.likedSongs(limit = 1, offset = 0) }.getOrNull()
                    ?: return@flow
                if (probe != null) {
                    val head = probe.items.firstOrNull()
                    val probeSig = "${probe.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                    val cachedSig = feedCache.likedSongsSignature(accountKey)
                    val headMatchesCached = cached.firstOrNull()?.spotifyTrackId == head?.track?.id.orEmpty()
                    if (cached.size == probe.total && ((cachedSig.isNotBlank() && probeSig == cachedSig) || headMatchesCached)) {
                        feedCache.saveLikedSongsMeta(accountKey, System.currentTimeMillis(), probeSig)
                        Log.i("SpotishitCache", "likedSongs background probe unchanged (sig=$probeSig): cache=hit items=${cached.size} pageFetches=0")
                        return@flow
                    }
                }
            }
            catalogRequest { Spotify.likedSongs(limit = 50) }.fold(
                onSuccess = { first ->
                    var pageFetches = 1
                    val songs = first.items.map { it.track.toSongModel().copy(addedAt = isoToEpochMillis(it.addedAt)) }.toMutableList()
                    rememberLikedIds(songs, accountKey)
                    // Incremental page merge: if the tail of the fetched prefix aligns with the cached
                    // list and accounts for the remaining total, reuse the unchanged cached suffix.
                    if (cached != null && !staleDurations && songs.isNotEmpty() && songs.size < first.total) {
                        val tailTrackId = songs.last().spotifyTrackId
                        val cachedIdx = if (tailTrackId.isNotBlank()) {
                            cached.indexOfFirst { it.spotifyTrackId == tailTrackId }
                        } else -1
                        if (cachedIdx >= 0 && songs.size + (cached.size - (cachedIdx + 1)) == first.total) {
                            songs += cached.subList(cachedIdx + 1, cached.size)
                        }
                    }
                    val firstPage = mergeWithConfirmed(songs.toList(), cached, accountKey)
                    if (cached == null) {
                        HomeCache.likedSongs = firstPage
                        feedCache.saveLikedSongs(accountKey, firstPage)
                        emit(Response.Success(firstPage))
                    }
                    var complete = songs.size >= first.total
                    var offset = songs.size
                    while (!complete && offset > 0 && !NetworkNotice.isPoorOrOffline(context)) {
                        val page = catalogRequest { Spotify.likedSongs(limit = 50, offset = offset) }.getOrNull()
                        if (page == null || page.items.isEmpty()) break
                        pageFetches++
                        val pageModels = page.items.map { it.track.toSongModel().copy(addedAt = isoToEpochMillis(it.addedAt)) }
                        rememberLikedIds(pageModels, accountKey)
                        songs += pageModels
                        offset += page.items.size
                        if (cached != null && !staleDurations && offset < first.total) {
                            val tailTrackId = songs.last().spotifyTrackId
                            val cachedIdx = if (tailTrackId.isNotBlank()) {
                                cached.indexOfFirst { it.spotifyTrackId == tailTrackId }
                            } else -1
                            if (cachedIdx >= 0 && songs.size + (cached.size - (cachedIdx + 1)) == first.total) {
                                songs += cached.subList(cachedIdx + 1, cached.size)
                                offset = songs.size
                            }
                        }
                        complete = offset >= first.total
                        if (cached == null && !complete) {
                            val merged = mergeWithConfirmed(songs.toList(), cached, accountKey)
                            HomeCache.likedSongs = merged
                            if (pageFetches % LIKED_CHECKPOINT_PAGES == 0) {
                                feedCache.saveLikedSongs(accountKey, merged)
                            }
                            emit(Response.Success(merged))
                        }
                    }
                    if (!complete && cached == null && pageFetches > 1 && pageFetches % LIKED_CHECKPOINT_PAGES != 0) {
                        feedCache.saveLikedSongs(accountKey, mergeWithConfirmed(songs.toList(), cached, accountKey))
                    }
                    if (complete) {
                        val listed = mergeWithConfirmed(songs.toList(), cached, accountKey)
                        HomeCache.likedSongs = listed
                        feedCache.saveLikedSongs(accountKey, listed)
                        emit(Response.Success(listed))
                        val head = first.items.firstOrNull()
                        val newSig = "${first.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                        feedCache.saveLikedSongsMeta(accountKey, System.currentTimeMillis(), newSig)
                        Log.i("SpotishitCache", "likedSongs refreshed: cache=${if (cached != null) "stale" else "miss"} items=${listed.size} pageFetches=$pageFetches sig=$newSig")
                        val freshIds = songs.mapTo(HashSet()) { it.id.toString() }
                        ConfirmedLikeStore.confirm(context, accountKey, freshIds)
                        val keep = listed.mapTo(HashSet()) { it.id.toString() }
                        ConfirmedLikeStore.load(context, accountKey, System.currentTimeMillis())
                            .values.filter { it.saved }.mapTo(keep) { it.songId }
                        reconcileLikedSongIds(context, keep)
                    }
                },
                onFailure = {
                    Log.e("Api", "getLikedSongs failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    /** Stores the liked preference of [songs], except songs whose confirmed removal is still recent. */
    private fun rememberLikedIds(songs: List<SongsModel>, accountKey: String) {
        val recent = ConfirmedLikeStore.load(context, accountKey, System.currentTimeMillis())
        songs.forEach { song ->
            val id = song.id.toString()
            if (recent[id]?.saved != false) {
                com.music.spotui.data.preferences.addLikedSongId(context, id)
            }
        }
    }

    /** A cached snapshot with the confirmed removals of [accountKey] applied. */
    private fun applyConfirmedCached(cached: List<SongsModel>, accountKey: String): List<SongsModel> =
        ConfirmedLikeRules.applyCached(
            cached,
            ConfirmedLikeStore.load(context, accountKey, System.currentTimeMillis()),
        ) { it.id.toString() }

    /**
     * A fresh list merged with the cached copy (through the connected provider, when
     * one is present) and then with the confirmed like changes of [accountKey].
     */
    private fun mergeWithConfirmed(fresh: List<SongsModel>, cached: List<SongsModel>?, accountKey: String): List<SongsModel> =
        ConfirmedLikeRules.applyFresh(
            mergeLikedSongs(fresh, cached),
            cached,
            ConfirmedLikeStore.load(context, accountKey, System.currentTimeMillis()),
        ) { it.id.toString() }

    /**
     * Keeps rows that the local recorder added but the web library does not
     * return yet. The merge is provided by the connected recording plugin;
     * without one the fresh result is used unchanged.
     */
    private fun mergeLikedSongs(fresh: List<SongsModel>, cached: List<SongsModel>?): List<SongsModel> {
        if (cached == null) return fresh
        @Suppress("UNCHECKED_CAST")
        return ProviderBridge.current().mergeLikedSongs(fresh, cached) as List<SongsModel>
    }

    suspend fun getAccount(force: Boolean = false): Flow<Response<AccountModel>> {
        offlineFlow<Response<AccountModel>>("getAccount")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = feedCache.account(accountKey)
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            var errorMessage = "Spotify not authenticated"
            val account = accountRefresh.load(accountKey, force, {
                if (accountKey.isNotBlank() && accountKey == accountCacheKey()) {
                    HomeCache.account = it
                    feedCache.saveAccount(accountKey, it)
                }
            }) {
                if (accountKey != accountCacheKey() || !SpotifyTokenProvider.ensureToken(context)) return@load null
                catalogRequest { Spotify.me() }.fold(
                    onSuccess = { u -> AccountModel(
                        name = u.displayName ?: u.id,
                        email = u.email ?: "",
                        imageUrl = u.images.firstOrNull()?.url ?: "",
                        plan = u.product?.replaceFirstChar { it.uppercase() } ?: "",
                    ).takeIf { accountKey == accountCacheKey() } },
                    onFailure = {
                        Log.e("Api", "getAccount failed", it)
                        errorMessage = it.message ?: "error"
                        null
                    },
                )
            }
            if (accountKey != accountCacheKey()) return@flow
            if (account != null && account != cached) emit(Response.Success(account))
            if (account == null && cached == null) emit(Response.Error(errorMessage))
        }
    }

    suspend fun getPlaylist(playlistId: String): Flow<Response<AlbumsModel>> {
        offlineFlow<Response<AlbumsModel>>("getPlaylist", playlistId)?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val cached = HomeCache.playlists[playlistId]
                ?: feedCache.playlist(accountKey, playlistId)?.also { HomeCache.playlists[playlistId] = it }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (playlistId.isBlank()) {
                emit(Response.Error("missing playlist id"))
                return@flow
            }
            val now = System.currentTimeMillis()
            val lastUpdated = feedCache.playlistUpdatedAtMs(accountKey, playlistId)
            if (cached != null && lastUpdated > 0L && (now - lastUpdated) in 0..HomeCache.LIST_FRESHNESS_WINDOW_MS) {
                return@flow
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensurePublicCatalogToken(context) } != true) {
                if (cached == null) {
                    emit(Response.Error("Spotify catalog unavailable"))
                }
                return@flow
            }
            catalogRequest { Spotify.playlist(playlistId) }.fold(
                onSuccess = { p ->
                    val model = AlbumsModel(
                        id = stableId("playlist:${p.id}"),
                        artists = p.owner?.displayName ?: "",
                        coverUri = p.images.firstOrNull { it.url.isNotBlank() }?.url
                            ?: cached?.coverUri?.takeIf { it.isNotBlank() }
                            ?: HomeCache.playlistCover(playlistId),
                        name = p.name,
                        time = stripHtml(p.description),
                        type = "playlist",
                        trackCount = p.tracks?.total ?: cached?.trackCount ?: 0,
                        collaborative = p.collaborative,
                        descriptionHtml = p.description.orEmpty(),
                    )
                    HomeCache.playlists[playlistId] = model
                    feedCache.savePlaylist(accountKey, playlistId, model)
                    emit(Response.Success(model))
                },
                onFailure = {
                    Log.e("Api", "getPlaylist failed", it)
                    if (cached == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        }
    }

    private fun stripHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return androidx.core.text.HtmlCompat
            .fromHtml(raw, androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
            .toString()
            .trim()
    }

    private fun pickAlbum(
        candidates: List<SpotifyAlbum>,
        albumName: String,
        artist: String,
    ): SpotifyAlbum? {
        if (candidates.isEmpty()) return null
        if (artist.isBlank()) {
            return candidates.firstOrNull { it.name.equals(albumName, ignoreCase = true) }
                ?: candidates.first()
        }
        val wantArtists = artist.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        fun artistMatches(a: SpotifyAlbum): Boolean {
            val names = a.artists.joinToString(" ") { it.name }.lowercase()
            return wantArtists.any { it.isNotBlank() && names.contains(it) }
        }
        val nameMatches = candidates.filter { it.name.equals(albumName, ignoreCase = true) }
        return nameMatches.firstOrNull { artistMatches(it) }
            ?: candidates.firstOrNull { artistMatches(it) }
            ?: nameMatches.firstOrNull()
            ?: candidates.first()
    }
}
