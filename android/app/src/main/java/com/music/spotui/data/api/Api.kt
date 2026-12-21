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
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumPage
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
import com.music.spotui.data.preferences.removeLikedSongIdsQuietly
import com.music.spotui.data.preferences.staleLikedSongIds
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.stream.PlaybackOfflineNetwork
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.update.NetworkNotice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
    /** The application context this instance was created with. */
    internal val appContext: Context get() = context

    private fun stableId(key: String): Int = key.hashCode() and 0x7fffffff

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

    /** Runs [block], an in-memory change, only while the account data read under [accountKey] and [generation] is current. */
    internal fun publish(accountKey: String, generation: Long, block: () -> Unit): Boolean =
        HomeCache.publish(context, accountKey, generation, block = block)

    /** [HomeCache.readCurrent] for callers outside this class. */
    internal fun <T : Any> readCurrent(accountKey: String, generation: Long, read: () -> T?, keep: (T) -> Unit = {}): T? =
        HomeCache.readCurrent(context, accountKey, generation, read, keep)

    /**
     * While the device has no usable internet connection, answers a catalog request from the
     * saved snapshots instead of the network, so Home, Library and saved lists stay usable.
     * Returns null when the device is online, or for the Downloads list, which is always local.
     * The snapshot calls are direct so the release shrinker keeps every method they need.
     */
    private fun <T> offlineFlow(name: String, id: String? = null): Flow<T>? {
        PlaybackOfflineNetwork.install(context)
        if (!PlaybackOfflineNetwork.offline() || id == HomeCache.DOWNLOADS_ID || id == HomeCache.CACHED_ID) return null
        return flow {
            @Suppress("UNCHECKED_CAST")
            emit(offlineValue(name, id) as T)
        }.flowOn(Dispatchers.IO)
    }

    /** The saved answer for [name], in the shape the matching online request emits. */
    private fun offlineValue(name: String, id: String?): Any {
        val response: Response<Any> = try {
            val key = accountCacheKey()
            val observed = HomeCache.generation()
            var data: Any? = when (name) {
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
            // Saved account data is shown only while the account it was read for is still current.
            if (data != null && name != "searchTracks" && !HomeCache.isCurrent(context, key, observed)) data = null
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
        /** Id of the shortcut that lists songs the playback cache can play without a connection. */
        const val CACHED_ID = "cached-offline"
        const val LIST_FRESHNESS_WINDOW_MS = 120_000L
        private const val PLAYLIST_FULL_REFRESH_MS = 30 * 60_000L
        private const val LIKED_CHECKPOINT_PAGES = 8
        private const val PLAYLIST_CHECKPOINT_PAGES = 4
        /** Songs asked for in one playlist page request. */
        private const val PLAYLIST_PAGE = 100
        /** Playlist page requests sent together when a whole playlist is read. */
        private const val PLAYLIST_PAGES_AT_ONCE = 5
        private val libraryRefresh = LibraryRefresh<List<LibraryEntry>>()
        private val followedArtistsRefresh = LibraryRefresh<List<ArtistsModel>>()
        private val accountRefresh = LibraryRefresh<AccountModel>()

        // Home, Albums and Artists are requested both by the start-up warm-up and by the Home
        // screen; callers that ask at the same time share one request.
        private val homeFetch = SharedFetch<com.metrolist.spotify.models.SpotifyHomeFeed>()
        private val albumsFetch = SharedFetch<com.metrolist.spotify.NewReleasesResponse>()

        /** How long a new-releases list is reused by [getAlbums] without asking again. */
        private const val ALBUMS_REUSE_MS = 10 * 60_000L

        /** The account and time of the last successful [getAlbums] request. */
        @Volatile
        private var albumsRefreshed: Pair<String, Long>? = null
        private val artistsFetch = SharedFetch<SpotifyPaging<SpotifyArtist>>()

        /** Changes whenever the account data is cleared (sign-in, sign-out, account switch). */
        private val generation = java.util.concurrent.atomic.AtomicLong()

        /**
         * Taken by every change of the in-memory account data ([publish]) and by [clear], so a
         * change checked against the account cannot interleave with a clear. Network requests
         * and offline catalog writes never run under it.
         */
        private val sessionLock = Any()

        /** The account key the in-memory data was loaded for, or null when none was loaded yet. */
        private var memoryKey: String? = null

        /** The current value of the clearing counter; a request reads it with its account key. */
        internal fun generation(): Long = generation.get()

        /**
         * True while [accountKey] is still the signed-in account's key (account and language)
         * and nothing has cleared the account data since [observed] was read. A request checks
         * this before it changes the in-memory copy or the offline catalog, so a response for a
         * previous account cannot replace the current account's data.
         */
        internal fun isCurrent(context: Context, accountKey: String, observed: Long): Boolean =
            accountKey.isNotBlank() && observed == generation.get() && accountKey == accountCacheKey(context)

        /**
         * True while the signed-in key is still [accountKey] (blank when nobody is signed in) and
         * nothing cleared the account data since [observed]. A response may be shown under this
         * condition; it is kept only under [isCurrent], which also needs a signed-in account.
         */
        internal fun isUnchanged(context: Context, accountKey: String, observed: Long): Boolean =
            observed == generation.get() && accountKey == accountCacheKey(context)

        /**
         * Reads account data with [read] (from memory or the offline catalog) and returns it only
         * while [isCurrent] still holds for [accountKey] and [observed] after the read; [keep]
         * places the value in memory under the same check. Returns null when the account changed
         * while the value was read, so data read for a previous account never reaches a screen.
         */
        internal fun <T : Any> readCurrent(
            context: Context,
            accountKey: String,
            observed: Long,
            read: () -> T?,
            keep: (T) -> Unit = {},
        ): T? {
            val value = read() ?: return null
            return if (publish(context, accountKey, observed) { keep(value) }) value else null
        }

        /**
         * Runs [block], which changes the in-memory account data, only while [isCurrent] holds
         * and, when [listKey] is given, [ticket] is the newest running fetch of that list. The
         * checks and [block] run under the lock [clear] takes, so a clear cannot happen in
         * between. Returns false, without running [block], otherwise.
         */
        internal fun publish(
            context: Context,
            accountKey: String,
            observed: Long,
            listKey: String? = null,
            ticket: Long = 0L,
            block: () -> Unit,
        ): Boolean = synchronized(sessionLock) {
            if (!isCurrent(context, accountKey, observed)) return false
            if (listKey != null && !isLatestLocked(listKey, ticket)) return false
            if (memoryKey != accountKey) {
                if (memoryKey != null) dropMemoryLocked()
                memoryKey = accountKey
            }
            block()
            true
        }

        /**
         * Drops the in-memory account data when it was loaded for a key other than [accountKey].
         * The key changes without a clear when the language changes while the process runs; the
         * data of the previous language is then not shown, and requests that started under the
         * previous key stop changing the account data.
         */
        internal fun checkScope(accountKey: String, observed: Long) {
            synchronized(sessionLock) {
                // A key read before an account change or another drop is out of date; it neither
                // drops the data loaded since nor installs itself. A later read installs the key.
                if (generation.get() != observed) return
                val held = memoryKey
                if (held == accountKey) return
                if (held != null) retireLocked(null)
                memoryKey = accountKey
            }
        }

        init {
            // A language change drops the data loaded in the previous language at once (the key
            // includes the language), not only at the next catalog request.
            com.music.spotui.stream.Lang.onScopeChanged =
                com.music.spotui.stream.Lang.ScopeListener { app -> scopedAccountKey(app) }
        }

        /**
         * The snapshot key of the signed-in account, with the in-memory account data checked
         * against it (see [checkScope]). The generation is read before the key, so a key read
         * before an account change can never drop the data of the account signed in after it.
         */
        internal fun scopedAccountKey(context: Context): String {
            val observed = generation.get()
            return accountCacheKey(context).also { checkScope(it, observed) }
        }

        /** Running network fetches of each track list (Liked Songs, playlists), by list key. Guarded by [sessionLock]. */
        private val listRunning = HashMap<String, java.util.TreeSet<Long>>()
        /** The newest fetch of each list that saved a complete list. Guarded by [sessionLock]. */
        private val listCompleted = HashMap<String, Long>()
        /**
         * The newest fetch started for each of the [LIST_STARTS_KEPT] lists fetched most recently.
         * Guarded by [sessionLock]. A list that dropped out counts as started at [forgottenStart],
         * the newest ticket among the dropped entries, so a probe never takes it for quiet when a
         * fetch may have started after the probe began (see [saveProbeIfQuiet]).
         */
        private val listStarted = object : LinkedHashMap<String, Long>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean {
                if (size <= LIST_STARTS_KEPT) return false
                forgottenStart = maxOf(forgottenStart, eldest.value)
                return true
            }
        }
        private var forgottenStart = 0L
        private const val LIST_STARTS_KEPT = 64
        private var listFetchCounter = 0L
        private val listWriteLock = Any()
        internal const val LIKED_LIST_KEY = "likedSongs"

        /**
         * Registers a new fetch of [listKey] and returns its ticket. While it runs, older fetches
         * of the same list stop changing it. Every ticket must be returned through
         * [finishListFetch], whatever the outcome of the fetch.
         */
        internal fun startListFetch(listKey: String): Long = synchronized(sessionLock) {
            val ticket = ++listFetchCounter
            listRunning.getOrPut(listKey) { java.util.TreeSet() }.add(ticket)
            listStarted.remove(listKey)
            listStarted[listKey] = ticket
            ticket
        }

        /** The ticket most recently handed out; a probe reads it before it starts (see [saveProbeIfQuiet]). */
        internal fun listTicket(): Long = synchronized(sessionLock) { listFetchCounter }

        /** How many lists the start record holds; for tests. */
        internal fun listStartsHeldForTest(): Int = synchronized(sessionLock) { listStarted.size }

        /**
         * True while [ticket] is the newest running fetch of [listKey] and no newer fetch saved a
         * complete list. When a newer fetch fails or is cancelled, the newest older fetch that is
         * still running becomes the newest again and may still save its list.
         */
        private fun isLatestLocked(listKey: String, ticket: Long): Boolean {
            val running = listRunning[listKey]
            if (running == null || running.isEmpty() || running.last() != ticket) return false
            return ticket > (listCompleted[listKey] ?: 0L)
        }

        /** See [isLatestLocked]. */
        internal fun isLatestFetch(listKey: String, ticket: Long): Boolean =
            synchronized(sessionLock) { isLatestLocked(listKey, ticket) }

        /** Returns [ticket] once its fetch has ended, successfully or not. */
        internal fun finishListFetch(listKey: String, ticket: Long) {
            synchronized(sessionLock) {
                val running = listRunning[listKey] ?: return
                running.remove(ticket)
                if (running.isEmpty()) {
                    listRunning.remove(listKey)
                    // Every later fetch gets a larger ticket, so the completed mark is needed only
                    // while fetches of the list run.
                    listCompleted.remove(listKey)
                }
            }
        }

        /**
         * Runs [save] only while [ticket] is the newest fetch of [listKey], so the checkpoint or
         * partial list of a superseded fetch cannot overwrite a newer, complete list. Returns the
         * result of [save], or false when the fetch was superseded.
         */
        internal fun saveListIfLatest(listKey: String, ticket: Long, save: () -> Boolean): Boolean =
            synchronized(listWriteLock) { isLatestFetch(listKey, ticket) && save() }

        /**
         * Finishes a fetch that loaded a complete list: [save] writes it to the offline catalog
         * and [publishMemory] places it in memory (with any side effects that belong to the
         * list). Both run only while [ticket] is the newest fetch of [listKey] and the account is
         * unchanged; afterwards older fetches of the list stop changing it. Returns false when
         * the fetch was superseded or the account data changed.
         */
        internal fun completeList(
            context: Context,
            accountKey: String,
            observed: Long,
            listKey: String,
            ticket: Long,
            save: () -> Unit,
            publishMemory: () -> Unit,
        ): Boolean = synchronized(listWriteLock) {
            val allowed = synchronized(sessionLock) {
                isLatestLocked(listKey, ticket) && isCurrent(context, accountKey, observed)
            }
            if (!allowed) return false
            save()
            // The list is on disk now, so memory follows unless the account changed or a newer
            // fetch completed meanwhile. A newer fetch that only started does not stop it: that
            // fetch replaces the list when it completes, and if it fails this list stays the
            // newest complete one. (A newer fetch cannot complete during [save], because it needs
            // [listWriteLock].)
            synchronized(sessionLock) {
                if (!isCurrent(context, accountKey, observed)) return false
                if (ticket <= (listCompleted[listKey] ?: 0L)) return false
                if (memoryKey != accountKey) {
                    if (memoryKey != null) dropMemoryLocked()
                    memoryKey = accountKey
                }
                publishMemory()
                listCompleted[listKey] = ticket
                true
            }
        }

        /**
         * Runs [block] under the account lock only while [ticket] is the newest fetch of [listKey]
         * that completed and the account is unchanged. Work that follows a completed list runs
         * after it, outside [completeList]; this keeps an older list from applying its result
         * after a newer one. Returns false when it did not run.
         */
        internal fun publishIfNewestComplete(
            context: Context,
            accountKey: String,
            observed: Long,
            listKey: String,
            ticket: Long,
            block: () -> Unit,
        ): Boolean = synchronized(sessionLock) {
            if (!isCurrent(context, accountKey, observed) || listCompleted[listKey] != ticket) return false
            block()
            true
        }

        /**
         * Runs [save], the refresh time recorded by a probe that found a list unchanged, only when
         * no fetch of [listKey] started after [seen] was read and none is running, and the account
         * is unchanged. Otherwise the list the probe confirmed may already have been replaced.
         */
        internal fun saveProbeIfQuiet(
            context: Context,
            accountKey: String,
            observed: Long,
            listKey: String,
            seen: Long,
            save: () -> Unit,
        ): Boolean = synchronized(listWriteLock) {
            val quiet = synchronized(sessionLock) {
                listRunning[listKey].isNullOrEmpty() && (listStarted[listKey] ?: forgottenStart) <= seen
            }
            if (!quiet || !isCurrent(context, accountKey, observed)) return false
            save()
            true
        }

        /**
         * Whether a held list was written before rows carried their durations, so it is read again
         * in full. Most rows of such a list have none. A few rows without a duration, which the
         * catalog itself sends for some tracks and which a new read would not fill, do not count;
         * otherwise every visit to a list holding one would read the whole list again.
         */
        internal fun durationsMissing(rows: List<SongsModel>): Boolean {
            var tracks = 0
            var missing = 0
            for (row in rows) {
                if (row.spotifyTrackId.isBlank()) continue
                tracks++
                if (row.durationMs <= 0) missing++
            }
            return missing > 0 && missing * 2 >= tracks
        }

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

        /** Recently opened playlist headers; older ones are read again from the offline catalog. */
        val playlists = RecentLists<AlbumsModel>(maxEntries = 64)

        /**
         * Track lists of the playlists opened most recently: at most [RECENT_PLAYLISTS] lists and
         * [RECENT_PLAYLIST_TRACKS] tracks in total (the newest list is always kept). Older lists are
         * read again from the offline catalog when reopened.
         */
        val playlistSongs = RecentLists<List<SongsModel>>(RECENT_PLAYLISTS, RECENT_PLAYLIST_TRACKS) { it.size }
        private const val RECENT_PLAYLISTS = 6
        private const val RECENT_PLAYLIST_TRACKS = 6_000

        fun playlistCover(id: String): String =
            home?.sections.orEmpty().asSequence().flatMap { it.items.asSequence() }
                .filterIsInstance<HomeItem.Playlist>()
                .firstOrNull { it.id == id && it.imageUrl.isNotBlank() }?.imageUrl
                ?: library?.firstOrNull { it.isPlaylist && it.spotifyId == id && it.coverUri.isNotBlank() }?.coverUri
                .orEmpty()

        @Volatile
        private var persistentCache: FeedSnapshotCache? = null

        /** Returns the shortcuts that head every library list: Liked Songs, Downloaded and Cached. */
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
            LibraryEntry(
                spotifyId = CACHED_ID,
                name = "Cached",
                subtitle = "Plays offline",
                coverUri = "",
                isPlaylist = true,
            ),
        )

        /**
         * Forgets the offline catalog instance, so the next use opens the files folder of the
         * current application; for tests, which get a new folder for each test.
         */
        internal fun forgetCatalogForTest() {
            synchronized(this) { persistentCache = null }
        }

        /** The offline catalog of this process, created on first use. */
        internal fun persistent(context: Context): FeedSnapshotCache {
            persistentCache?.let { return it }
            synchronized(this) {
                persistentCache?.let { return it }
                val app = context.applicationContext
                // Saves for any key but the signed-in account's are refused, so a response that
                // arrives after a sign-out, an account switch or a language change cannot replace
                // or remove the current account's catalog. Folders are created and removed under
                // [sessionLock], so the folder of an account that signs in meanwhile is kept.
                val created = FeedSnapshotCache(
                    java.io.File(app.filesDir, "feed_snapshot"),
                    { accountCacheKey(app) },
                    { step -> synchronized(sessionLock) { step.run() } },
                )
                persistentCache = created
                return created
            }
        }

        /**
         * Restores the last account snapshot into memory. The values are placed together, only
         * where memory holds nothing newer, and not at all when the account data was cleared
         * while they were read.
         */
        fun hydrate(context: Context) {
            val observed = generation.get()
            val key = accountCacheKey(context)
            if (key.isBlank()) return
            val cache = persistent(context)
            val savedHome = cache.home(key)
            val savedAlbums = cache.albums(key)
            val savedArtists = cache.artists(key)
            val savedLibrary = cache.library(key)
            val savedAccount = cache.account(key)
            val savedLiked = cache.likedSongs(key)
            // The Home chips and the rows of Music, Podcasts and Audiobooks, so a chip opens on
            // its last rows without waiting for the network.
            val savedFacets = com.music.spotui.ui.screens.HomeFacets.readStored(cache, key)
            publish(context, key, observed) {
                if (home == null) home = savedHome
                if (albums == null) albums = savedAlbums
                if (artists == null) artists = savedArtists
                if (library == null) library = savedLibrary
                if (account == null) account = savedAccount
                if (likedSongs == null) likedSongs = savedLiked
                com.music.spotui.ui.screens.HomeFacets.restoreStored(savedFacets)
            }
        }

        /**
         * Removes the offline catalog of [owner] (see [accountOwner]), the login that signed out,
         * in every language, and the older builds' catalog file when it belongs to that login, as
         * an explicit log out did before each account had its own folder: the removal is recorded
         * ([markCatalogRemoval]) and then run ([removeSignedOutCatalog]). [SpotifySession.logOut]
         * calls the two steps itself, the record before the session is cleared and the removal
         * after; an account switch or a language change keeps every catalog.
         */
        fun forgetSignedOutCatalog(context: Context, owner: String) {
            if (owner.isBlank()) return
            markCatalogRemoval(context, owner)
            removeSignedOutCatalog(context, owner)
        }

        /**
         * Records that the offline catalog of [owner] is to be removed. [SpotifySession.logOut]
         * calls it under the session change lock before it clears the session, so the record
         * always belongs to the Log out of the login it names; a removal that does not finish (a
         * step fails, or the process stops) runs again the next time the catalog is opened. The
         * record is dropped when [owner] signs in again ([cancelCatalogRemoval]).
         */
        internal fun markCatalogRemoval(context: Context, owner: String) {
            if (owner.isBlank()) return
            val app = context.applicationContext
            if (!FeedSnapshotCache.markRemoval(java.io.File(app.filesDir, "feed_snapshot"), owner)) {
                Log.w("Api", "record of the offline catalog removal was not written; the catalog of the signed-out login is kept")
            }
        }

        /**
         * Drops the record of a pending removal of [owner]'s offline catalog, for a sign-in of that
         * login (H38). Called by [SpotifySession.changeSession] under [sessionLock] together with
         * storing the new session, and the removal checks the record under the same lock before it
         * moves the folder aside, so a removal that starts late never removes the catalog of a
         * login that signed in again, whichever catalog instance or folder selection is in use.
         */
        internal fun cancelCatalogRemoval(context: Context, owner: String) {
            if (owner.isBlank()) return
            val app = context.applicationContext
            FeedSnapshotCache.cancelRemoval(java.io.File(app.filesDir, "feed_snapshot"), owner)
        }

        /**
         * Runs the recorded removal of [owner]'s offline catalog on a background thread. Nothing
         * is removed when the record was dropped meanwhile ([cancelCatalogRemoval]) or [owner] is
         * signed in by then. The login's queued like changes are removed by
         * [SpotifySession.logOut] before the session is cleared ([LikeQueue.forgetAccount]).
         */
        internal fun removeSignedOutCatalog(context: Context, owner: String) {
            if (owner.isBlank()) return
            val app = context.applicationContext
            Thread({
                if (!persistent(app).removeLogin(owner)) {
                    Log.w("Api", "offline catalog of the signed-out login was not fully removed; it is tried again at the next start")
                }
            }, "spotishit-catalog-signout").apply {
                isDaemon = true
                start()
            }
        }

        /** Callbacks run after the account data was retired; see [addRetireListener]. */
        private val retireListeners = java.util.concurrent.CopyOnWriteArrayList<Runnable>()

        /**
         * Registers [listener], which drops data of its own that belongs to the account (for
         * example the lists the media browser loaded). It runs after every [retireAccount], once
         * the lock is released.
         */
        fun addRetireListener(listener: Runnable) {
            retireListeners.addIfAbsent(listener)
        }

        fun removeRetireListener(listener: Runnable) {
            retireListeners.remove(listener)
        }

        /**
         * Retires the account data of the signed-in session. This is the one place that drops
         * account data; it runs once per account change ([SpotifySession.changeSession]), from
         * [clear], and (without listeners) from [checkScope] when the key changes with the
         * language. The offline catalog on disk is not changed: each account keeps its own
         * folder there ([FeedSnapshotCache]), and saves for any key but the signed-in one are
         * refused. Under [sessionLock] it changes the generation, ends every list fetch and
         * shared request, and drops every in-memory, account-scoped cache: this object's values,
         * the profile header ([ProfileCache]), the Home chip sections
         * ([com.music.spotui.ui.screens.HomeFacets]) and the followed podcasts in memory
         * ([com.music.spotui.podcast.Podcasts]; their stored copy is kept per account). A
         * request that read the previous key or generation can then no longer change any of
         * them. [whileLocked] runs under the same lock after the caches were dropped: the session
         * change stores the new cookies there, so no change checked against the previous key can
         * land in between. The generation is raised again after [whileLocked], so a reader that
         * saw the first raise but still read the previous session's cookie holds a generation that
         * is already out of date. Listeners run after the lock was released.
         */
        internal fun retireAccount(context: Context?, whileLocked: () -> Unit = {}) {
            synchronized(sessionLock) {
                retireLocked(context)
                forgetLikedHeartsLocked(context)
                whileLocked()
                generation.incrementAndGet()
            }
            for (listener in retireListeners) {
                runCatching { listener.run() }.onFailure { Log.w("Api", "retire listener failed", it) }
            }
            // The widgets' rows of the previous account are removed on a background thread,
            // because the widget preferences may not be loaded yet. Rows the account signed in
            // now saved before the thread runs are kept (see WidgetFeed.forgetAccount).
            val app = context?.applicationContext ?: runCatching { com.music.spotui.MyApplication.instance }.getOrNull()
            if (app != null) {
                Thread({ com.music.spotui.ui.widget.WidgetFeed.forgetAccount(app) }, "spotishit-widget-account").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        /** The part of [retireAccount] that runs under [sessionLock]. */
        private fun retireLocked(context: Context?) {
            generation.incrementAndGet()
            endFetchesLocked()
            dropMemoryLocked()
            memoryKey = null
            ProfileCache.resetLocked()
            com.music.spotui.ui.screens.HomeFacets.clear()
            com.music.spotui.podcast.Podcasts.forgetAccount(context)
        }

        /**
         * Empties the app-wide liked state that every heart reads (the `LikedSongs` preference
         * file), which holds the signed-in account's Liked Songs only. The account signed in next
         * fills it again from its own Liked Songs (see [Api.rememberLikedIds]). The change is made
         * in memory at once and written in the background, so it adds no disk work under the lock.
         */
        private fun forgetLikedHeartsLocked(context: Context?) {
            val app = context?.applicationContext
                ?: runCatching { com.music.spotui.MyApplication.instance }.getOrNull()
                ?: return
            app.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE).edit().clear().apply()
        }

        /**
         * The local song ids of the Liked Songs stored for [accountKey] in the offline catalog,
         * complete or partial, or an empty list when none is stored. Reads from disk.
         */
        internal fun storedLikedSongIds(context: Context, accountKey: String): List<String> =
            if (accountKey.isBlank()) emptyList()
            else persistent(context).likedSongs(accountKey)?.map { it.id.toString() }.orEmpty()

        /** Runs [block] under the lock that guards the account data; used by [ProfileCache]. */
        internal fun <T> underAccountLock(block: () -> T): T = synchronized(sessionLock) { block() }

        /**
         * Retires the in-memory account data (see [retireAccount]). The offline catalog keeps
         * each account's folder (see [FeedSnapshotCache]).
         */
        fun clear() {
            retireAccount(null)
        }

        /** Ends every running list fetch and shared request; their results are no longer kept. */
        private fun endFetchesLocked() {
            listRunning.clear()
            listCompleted.clear()
            listStarted.clear()
            homeFetch.invalidate()
            albumsFetch.invalidate()
            artistsFetch.invalidate()
            libraryRefresh.invalidate()
            followedArtistsRefresh.invalidate()
            accountRefresh.invalidate()
        }

        private fun dropMemoryLocked() {
            albums = null
            artists = null
            home = null
            library = null
            account = null
            likedSongs = null
            playlists.clear()
            playlistSongs.clear()
            completeLists.clear()
        }

        /** The list id of Liked Songs in [completeLists]; playlists use `playlist:<id>`. */
        internal const val LIKED_LIST = "liked"

        /**
         * The list object last placed in memory as complete, per list id ([LIKED_LIST] or
         * `playlist:<id>`). Length alone cannot tell a complete list from the first page of a later
         * fetch, so a page may replace only a value that is not the complete one recorded here.
         * Read and changed under [sessionLock].
         */
        private val completeLists = HashMap<String, List<SongsModel>>()

        /**
         * Records [rows], just placed in memory, as the complete value of [listId]. Records of
         * lists that memory no longer holds (a playlist that left [playlistSongs], or a value that
         * was replaced) are dropped at the same time, so the record never outgrows memory (M40).
         */
        internal fun markComplete(listId: String, rows: List<SongsModel>) {
            synchronized(sessionLock) {
                completeLists[listId] = rows
                completeLists.entries.removeAll { (id, value) -> !isResidentLocked(id, value) }
            }
        }

        /** True when memory still holds [value] as the list [id]. Called under [sessionLock]. */
        private fun isResidentLocked(id: String, value: List<SongsModel>): Boolean = when {
            id == LIKED_LIST -> likedSongs === value
            id.startsWith("playlist:") -> playlistSongs[id.removePrefix("playlist:")] === value
            else -> false
        }

        /** The number of complete-list records kept now, for tests. */
        internal fun completeListCountForTest(): Int = synchronized(sessionLock) { completeLists.size }

        /** True when [rows] is the value recorded as complete for [listId]. */
        internal fun isComplete(listId: String, rows: List<SongsModel>?): Boolean =
            rows != null && synchronized(sessionLock) { completeLists[listId] === rows }

        /**
         * True when [page], the rows a fetch loaded so far, may replace [current] in memory: when
         * memory holds no list, or a list that is not known to be complete and is not longer than
         * the page. A complete list stays until the fetch completes.
         */
        internal fun pageMayReplace(listId: String, current: List<SongsModel>?, page: List<SongsModel>): Boolean =
            current == null || (!isComplete(listId, current) && current.size <= page.size)

        /** Marks the cached Liked Songs snapshot as needing a background staleness check on next open. */
        fun invalidateLikedSongs(context: Context) {
            invalidateLikedSongs(context, accountCacheKey(context))
        }

        /**
         * Marks the stored Liked Songs of [accountKey] as needing a staleness check. The key is
         * the one read before the change started, so a change confirmed after another account
         * signed in marks the list of the account it was made for.
         */
        internal fun invalidateLikedSongs(context: Context, accountKey: String) {
            if (accountKey.isBlank()) return
            persistent(context).invalidateLikedSongs(accountKey)
        }

        /** Marks the cached playlist snapshot as needing a background staleness check on next open. */
        fun invalidatePlaylist(context: Context, playlistId: String) {
            invalidatePlaylist(context, playlistId, accountCacheKey(context))
        }

        /** Like [invalidatePlaylist], for the account [accountKey] read before the change started. */
        internal fun invalidatePlaylist(context: Context, playlistId: String, accountKey: String) {
            if (playlistId.isBlank() || accountKey.isBlank()) return
            persistent(context).invalidatePlaylist(accountKey, playlistId)
        }

        /** Removes a track from the in-memory and on-disk playlist snapshot immediately after a confirmed removal. */
        fun removeTrackFromPlaylistSnapshot(context: Context, playlistId: String, trackId: String) {
            removeTrackFromPlaylistSnapshot(context, playlistId, trackId, scope(context))
        }

        /**
         * Like [removeTrackFromPlaylistSnapshot], for the account [scope] that was read before the
         * removal was sent. Memory and the stored list change only while that account is still
         * signed in; otherwise only its stored list is marked for a staleness check.
         */
        internal fun removeTrackFromPlaylistSnapshot(context: Context, playlistId: String, trackId: String, scope: Scope) {
            if (playlistId.isBlank() || trackId.isBlank()) return
            val key = scope.key
            if (key.isBlank()) return
            val cache = persistent(context)
            val removed = setOf(trackId)
            // Memory and the stored list are each filtered as they are now, under the lock that
            // every list write takes, so a list saved meanwhile is never replaced by an older copy
            // and a partial list is never stored as complete (H33). The stored list keeps its
            // complete or partial mark; when it cannot be rewritten it is marked stale.
            synchronized(listWriteLock) {
                val current = publish(context, key, scope.generation) {
                    val held = playlistSongs[playlistId]
                    if (held != null) {
                        val remaining = held.filterNot { it.spotifyTrackId in removed }
                        if (remaining.size != held.size) {
                            val complete = isComplete("playlist:$playlistId", held)
                            playlistSongs[playlistId] = remaining
                            if (complete) markComplete("playlist:$playlistId", remaining)
                        }
                    }
                }
                if (current) cache.removePlaylistTracks(key, playlistId, removed)
            }
            cache.invalidatePlaylist(key, playlistId)
        }

        /**
         * Applies [edit] to the songs held for [playlistId], in memory and in the stored list,
         * each as it is now, for the account [scope] read before the change. A change made in
         * the app (a new order, songs taken out) is shown this way before the playlist service
         * confirms it. A complete list stays marked complete. The stored list is also marked for
         * a staleness check, so the next visit compares it with the playlist service.
         */
        internal fun editPlaylistSnapshot(
            context: Context,
            playlistId: String,
            scope: Scope,
            edit: (List<SongsModel>) -> List<SongsModel>,
        ) {
            if (playlistId.isBlank()) return
            val key = scope.key
            if (key.isBlank()) return
            val cache = persistent(context)
            synchronized(listWriteLock) {
                val current = publish(context, key, scope.generation) {
                    val held = playlistSongs[playlistId]
                    if (held != null) {
                        val edited = edit(held)
                        if (edited != held) {
                            val complete = isComplete("playlist:$playlistId", held)
                            playlistSongs[playlistId] = edited
                            if (complete) markComplete("playlist:$playlistId", edited)
                        }
                    }
                }
                if (current) cache.editPlaylistTracks(key, playlistId) { stored -> edit(stored) }
            }
            cache.invalidatePlaylist(key, playlistId)
        }

        /**
         * The account key and the generation a change read before it started (see [publish]),
         * read together once, so the checks that need the login ([owner]), the key and the
         * generation use one consistent session.
         */
        internal data class Scope(val key: String, val generation: Long) {
            /** The login of [key]: the session cookie hash without the language (see [accountOwner]). */
            val owner: String get() = ownerOfKey(key)
        }

        /**
         * Reads the [Scope] of the signed-in account now. The generation is read first; an
         * account change raises it again after the new session is stored (see [retireAccount]),
         * so a scope that pairs the previous session with a new generation never passes a check.
         */
        internal fun scope(context: Context): Scope {
            val observed = generation.get()
            return Scope(accountCacheKey(context), observed)
        }

        /** The login an account key belongs to: [accountCacheKey] without its language suffix. */
        internal fun ownerOfKey(key: String): String =
            if (key.length > 65 && key[64] == '-') key.substring(0, 64) else key

        /**
         * Replaces the in-memory library list with [transform] applied to it, only while the
         * account [scope] was read for is still signed in and its data was not cleared. Used
         * after a change the account confirmed, such as a rename or a removal.
         */
        internal fun editLibrary(context: Context, scope: Scope, transform: (List<LibraryEntry>) -> List<LibraryEntry>): Boolean =
            publish(context, scope.key, scope.generation) { library = library?.let(transform) }

        /**
         * Ends the shared result of the last library load after a change the account confirmed,
         * so the next Library load reads the account again instead of the five-minute copy.
         */
        internal fun libraryChanged() = libraryRefresh.invalidate()

        /** Saves the account header for [context] and the current snapshot key. */
        fun saveAccount(context: Context, value: AccountModel) {
            saveAccount(context, accountCacheKey(context), generation.get(), value)
        }

        /**
         * Saves the account header of [accountKey], read with [observed], only while that account
         * is still signed in and its data was not cleared. [onCurrent] runs with the in-memory
         * change, for example to show the profile. Returns false when nothing was saved.
         */
        internal fun saveAccount(
            context: Context,
            accountKey: String,
            observed: Long,
            value: AccountModel,
            onCurrent: () -> Unit = {},
        ): Boolean {
            if (!publish(context, accountKey, observed) {
                    account = value
                    onCurrent()
                }
            ) return false
            persistent(context).saveAccount(accountKey, value)
            return true
        }

        /** Like [clear], with [context] for the stored copies that need it. */
        fun clear(context: Context) {
            retireAccount(context)
        }

        /**
         * Removes [songId] from the cached Liked Songs snapshot of [accountKey]. Used
         * when Spotify has confirmed a removal, so that the snapshot no longer shows it.
         */
        internal fun removeLikedFromSnapshot(context: Context, accountKey: String, songId: String, observed: Long = generation.get()) {
            removeLikedFromSnapshot(context, accountKey, setOf(songId), observed)
        }

        /**
         * Removes the songs [songIds] from the Liked Songs of [accountKey], in memory and in the
         * stored list, each filtered as it is now under the lock that every list write takes (H33).
         * A complete list stays complete and a partial one stays partial; a stored list that
         * cannot be rewritten is marked stale. A removal confirmed for an account that is no
         * longer signed in changes neither memory nor that account's stored list. In every case
         * the stored list is marked for a staleness check, so it is read again on its next open.
         */
        internal fun removeLikedFromSnapshot(context: Context, accountKey: String, songIds: Set<String>, observed: Long = generation.get()) {
            if (accountKey.isBlank() || songIds.isEmpty()) return
            val cache = persistent(context)
            synchronized(listWriteLock) {
                val current = publish(context, accountKey, observed) {
                    val held = likedSongs
                    if (held != null) {
                        val remaining = held.filterNot { it.id.toString() in songIds }
                        if (remaining.size != held.size) {
                            val complete = isComplete(LIKED_LIST, held)
                            likedSongs = remaining
                            if (complete) markComplete(LIKED_LIST, remaining)
                        }
                    }
                }
                if (current) cache.removeLikedSongs(accountKey, songIds)
            }
            cache.invalidateLikedSongs(accountKey)
        }

        /**
         * The identity of the signed-in session without the language: the SHA-256 of the session
         * cookie as hex, or an empty string when signed out. Work that has to reach the same
         * account later whatever the language (queued like changes, see [LikeQueue]) is
         * stored under it.
         */
        internal fun accountOwner(context: Context): String {
            val spDc = SpotifySession.spDc(context)
            if (spDc.isBlank()) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(spDc.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { byte -> String.format("%02x", byte) }
        }

        internal fun accountCacheKey(context: Context): String {
            val raw = accountOwner(context)
            if (raw.isBlank()) return ""
            // A process started without a screen (widget, media service, scheduled job) has not
            // initialised the language yet; the saved choice is read so the key matches the one
            // the screens use.
            com.music.spotui.stream.Lang.prime(context)
            return com.music.spotui.stream.Lang.scope(raw)
        }
    }

    /**
     * Places the part of Liked Songs loaded so far in memory under the checks of
     * [HomeCache.publish], only when memory holds no list or a partial one that is not longer
     * ([HomeCache.pageMayReplace]), so the first page of one fetch never replaces the complete
     * list another fetch placed, even when both have the same length. Returns true when placed.
     */
    private fun publishPartialLiked(accountKey: String, generation: Long, listKey: String, ticket: Long, rows: List<SongsModel>): Boolean {
        var placed = false
        HomeCache.publish(context, accountKey, generation, listKey, ticket) {
            if (HomeCache.pageMayReplace(HomeCache.LIKED_LIST, HomeCache.likedSongs, rows)) {
                HomeCache.likedSongs = rows
                placed = true
            }
        }
        return placed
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

    /** New releases for Home. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getAlbums(force: Boolean = false): Flow<Response<List<AlbumsModel>>> {
        offlineFlow<Response<List<AlbumsModel>>>("getAlbums")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(context, accountKey, generation, { HomeCache.albums ?: feedCache.albums(accountKey) }) {
                if (HomeCache.albums == null) HomeCache.albums = it
            }
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            // Each album page reads this list for its cover and artist line; a list refreshed in
            // the last few minutes for the same account is not requested again.
            val refreshed = albumsRefreshed
            if (!force && cached != null && refreshed != null && refreshed.first == accountKey &&
                System.currentTimeMillis() - refreshed.second in 0..ALBUMS_REUSE_MS
            ) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) {
                if (cached == null) {
                    emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                }
                return@flow
            }
            albumsFetch.load(accountKey, force) { Spotify.newReleases(limit = 20) }.fold(
                onSuccess = { resp ->
                    val list = resp.albums?.items.orEmpty().map { it.toAlbumModel() }
                    if (!publish(accountKey, generation) { HomeCache.albums = list }) return@fold
                    albumsRefreshed = accountKey to System.currentTimeMillis()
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
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(context, accountKey, generation, { feedCache.followedArtists(accountKey) })
            emit(cached.orEmpty())
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            val models = followedArtistsRefresh.load(accountKey, force, { feedCache.saveFollowedArtists(accountKey, it) }) {
                if (accountKey != accountCacheKey() || !SpotifyTokenProvider.ensureToken(context)) return@load null
                fetchAllPagesResult { offset -> catalogRequest { Spotify.myArtists(limit = 50, offset = offset) } }
                    .onFailure { Log.e("Api", "getFollowedArtists failed; keeping cached data", it) }
                    .getOrNull()?.takeIf { accountKey == accountCacheKey() }?.map { it.toArtistModel() }
            }
            if (models != null && models != cached && HomeCache.isCurrent(context, accountKey, generation)) emit(models)
        }
    }

    /** Top artists for Home. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getArtists(force: Boolean = false): Flow<Response<List<ArtistsModel>>> {
        offlineFlow<Response<List<ArtistsModel>>>("getArtists")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(context, accountKey, generation, { HomeCache.artists ?: feedCache.artists(accountKey) }) {
                if (HomeCache.artists == null) HomeCache.artists = it
            }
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
            artistsFetch.load(accountKey, force) { Spotify.topArtists(limit = 20) }.fold(
                onSuccess = { paging ->
                    val list = paging.items.map { it.toArtistModel() }
                    if (!publish(accountKey, generation) { HomeCache.artists = list }) return@fold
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

    /** The Home feed. With [force], a result shared from the last few seconds is not reused. */
    suspend fun getHomeFeed(force: Boolean = false): Flow<Response<HomeFeedModel>> {
        offlineFlow<Response<HomeFeedModel>>("getHomeFeed")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(context, accountKey, generation, { HomeCache.home ?: feedCache.home(accountKey) }) {
                if (HomeCache.home == null) HomeCache.home = it
            }
            if (cached != null) {
                com.music.spotui.ui.widget.WidgetFeed.homeLoaded(context, cached, accountKey, generation)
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
            homeFetch.load(accountKey, force) { catalogRequest { Spotify.home(sectionItemsLimit = 20) } }.fold(
                onSuccess = { feed ->
                    if (!HomeCache.isCurrent(context, accountKey, generation)) return@fold
                    val sections = feed.sections.mapNotNull { section ->
                        val items = section.items
                            .distinctBy { it.uri }
                            .mapNotNull { it.toHomeItem() }
                            .distinctBy { it::class.simpleName + "|" + it.name.lowercase() }
                        if (items.isEmpty()) null
                        else HomeSection(title = section.title ?: "", items = items)
                    }.distinctBy { it.title.lowercase().ifBlank { it.hashCode().toString() } }
                    val model = HomeFeedModel(greeting = feed.greeting ?: "", sections = sections)
                    val published = publish(accountKey, generation) {
                        HomeCache.home = model
                        com.music.spotui.ui.screens.HomeFacets.rememberChips(feed.chips)
                    }
                    if (!published) return@fold
                    feedCache.saveHome(accountKey, model)
                    com.music.spotui.ui.screens.HomeFacets.saveChips(feedCache, accountKey, feed.chips)
                    com.music.spotui.ui.widget.WidgetFeed.homeLoaded(context, model, accountKey, generation)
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
        // Shows and episodes appear under the Podcasts and Audiobooks filters (HomeFacets).
        is com.metrolist.spotify.models.SpotifyHomeFeedItem.Show -> null
        is com.metrolist.spotify.models.SpotifyHomeFeedItem.Episode -> null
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
                val model =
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
                        )
                emit(Response.Success(model.copy(discographyPending = true)))
                // The overview carries only the first page of each release group. The complete,
                // de-duplicated discography follows as a second emission so the page shows at once.
                val all = Spotify.artistDiscography(o.id.ifBlank { artistId })
                    .onFailure { Log.w("Api", "artist discography failed for $artistId", it) }
                    .getOrNull()
                    .orEmpty()
                val known = all.mapTo(HashSet()) { it.id }
                val extra = o.popularReleases.filter { it.id !in known }
                val full = if (all.isEmpty()) emptyList() else (all + extra).map { it.toAlbumModel() }
                emit(Response.Success(model.copy(discography = full)))
            },
            onFailure = {
                Log.e("Api", "getArtistOverview failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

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
     * around them, the release date, kind of release, label and copyright lines. The album is
     * found by a catalog search and read with one album request.
     */
    suspend fun getAlbumPage(albumName: String, artist: String = ""): Flow<Response<AlbumPage>> = flow {
        AlbumPageCache.get(albumName, artist)?.let { page ->
            emit(Response.Success(page))
            return@flow
        }
        emit(Response.Loading())
        if (albumName.isBlank()) {
            emit(Response.Success(AlbumPage(emptyList(), AlbumDetails())))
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
            emit(Response.Success(AlbumPage(emptyList(), AlbumDetails())))
            return@flow
        }
        Spotify.album(albumId).fold(
            onSuccess = { full ->
                val page = AlbumPage(full.tracks?.items.orEmpty().map { it.toSongModel() }, full.toAlbumDetails())
                if (page.songs.isNotEmpty()) AlbumPageCache.put(albumName, artist, page)
                emit(Response.Success(page))
            },
            onFailure = {
                Log.e("Api", "getAlbumSongs failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    private fun SpotifyAlbum.toAlbumDetails(): AlbumDetails = AlbumDetails(
        releaseDate = releaseDate.orEmpty(),
        precision = releaseDatePrecision.orEmpty().lowercase(),
        type = albumType.orEmpty().lowercase(),
        label = label.orEmpty(),
        copyrights = copyrights.mapNotNull { AlbumDetails.copyrightLine(it.text, it.type) }.distinct(),
        id = id,
    )

    suspend fun getPlaylistSongs(playlistId: String): Flow<Response<List<SongsModel>>> {
        offlineFlow<Response<List<SongsModel>>>("getPlaylistSongs", playlistId)?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            // Rows are kept (in memory and in the offline catalog) only for the signed-in account
            // that started the request. A request without an account, for a public playlist opened
            // while signed out, still shows its rows as long as nobody signs in meanwhile.
            fun current() = HomeCache.isCurrent(context, accountKey, generation)
            fun visible() = HomeCache.isUnchanged(context, accountKey, generation)
            val cached = HomeCache.readCurrent(
                context, accountKey, generation,
                { HomeCache.playlistSongs[playlistId] ?: feedCache.playlistSongs(accountKey, playlistId) },
            ) { if (HomeCache.playlistSongs[playlistId] == null) HomeCache.playlistSongs[playlistId] = it }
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
            val staleDurations = cached != null && HomeCache.durationsMissing(cached)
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
            val listKey = "playlist:$playlistId"
            if (cached != null && canProbe && !staleDurations) {
                val seen = HomeCache.listTicket()
                val probe = catalogRequest { Spotify.playlistTracks(playlistId, limit = 1, offset = 0) }.getOrNull()
                    ?: return@flow
                val head = probe.items.firstOrNull()
                val probeSig = "${probe.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                val cachedSig = feedCache.playlistSignature(accountKey, playlistId)
                if (cached.size == probe.total && probeSig == cachedSig) {
                    // The confirmation is recorded only when no fetch of this list ran meanwhile,
                    // because the list it confirms may have been replaced since.
                    HomeCache.saveProbeIfQuiet(context, accountKey, generation, listKey, seen) {
                        feedCache.savePlaylistMeta(accountKey, playlistId, System.currentTimeMillis(), probeSig, false)
                    }
                    Log.i("SpotishitCache", "playlistSongs($playlistId) background probe unchanged (sig=$probeSig): cache=hit items=${cached.size} pageFetches=0")
                    return@flow
                }
            }
            if (cached != null) {
                Log.i("SpotishitCache", "playlistSongs($playlistId) full read: items=${cached.size} probe=$canProbe staleDurations=$staleDurations noDuration=${cached.count { it.durationMs <= 0 && it.spotifyTrackId.isNotBlank() }}")
            }
            // Only the newest running fetch of this playlist changes it (see HomeCache.startListFetch).
            // The ticket is returned in every outcome, including cancellation of the request.
            val ticket = HomeCache.startListFetch(listKey)
            try {
                catalogRequest { Spotify.playlistTracks(playlistId, limit = PLAYLIST_PAGE) }.fold(
                    onSuccess = { first ->
                        if (!visible()) return@fold
                        var pageFetches = 1
                        val songs = first.items.mapNotNull { it.toPlaylistSong() }.toMutableList()
                        var offset = first.items.size
                        var savedCount = 0
                        var checkpointPages = 0
                        var listed = false
                        try {
                            while (offset < first.total) {
                                if (cached == null) {
                                    if (!visible()) return@fold
                                    val partial = songs.toList()
                                    // Shown only while this is the newest fetch of the account that
                                    // started it, or, signed out, while nobody signed in meanwhile.
                                    // The rows loaded so far only fill an empty place or extend a
                                    // shorter partial list; a longer list, or a complete one that
                                    // another fetch placed while this one started, is kept.
                                    var extended = false
                                    val shown = (HomeCache.publish(context, accountKey, generation, listKey, ticket) {
                                        if (HomeCache.pageMayReplace("playlist:$playlistId", HomeCache.playlistSongs[playlistId], partial)) {
                                            HomeCache.playlistSongs[playlistId] = partial
                                            extended = true
                                        }
                                    } && extended) || (accountKey.isBlank() && visible() && HomeCache.isLatestFetch(listKey, ticket))
                                    // Shown before the checkpoint is written, so a slow write cannot
                                    // delay the rows past an account change.
                                    if (shown) emit(Response.Success(partial))
                                    // The first page is saved so the list opens offline, then every few
                                    // pages; each save rewrites the whole list, so saving after every
                                    // page would write it many times over. A partial list is stored
                                    // as incomplete, so it is never taken for the complete one.
                                    if (pageFetches == 1 || pageFetches - checkpointPages >= PLAYLIST_CHECKPOINT_PAGES) {
                                        val saved = current() && HomeCache.saveListIfLatest(listKey, ticket) {
                                            feedCache.savePartialPlaylistSongs(accountKey, playlistId, partial)
                                        }
                                        if (saved) savedCount = partial.size
                                        checkpointPages = pageFetches
                                    }
                                }
                                if (offset == 0 || NetworkNotice.isPoorOrOffline(context)) return@fold
                                // The next pages are requested together, a few at a time, and added
                                // in order. Reading stops at the first page that fails or comes back
                                // empty; after a short page the next round starts where it ended.
                                val offsets = (0 until PLAYLIST_PAGES_AT_ONCE)
                                    .map { offset + it * PLAYLIST_PAGE }
                                    .filter { it < first.total }
                                val pages = coroutineScope {
                                    offsets.map { at ->
                                        async { catalogRequest { Spotify.playlistTracks(playlistId, limit = PLAYLIST_PAGE, offset = at) }.getOrNull() }
                                    }.awaitAll()
                                }
                                for ((index, page) in pages.withIndex()) {
                                    if (offset != offsets[index]) break
                                    if (page == null || page.items.isEmpty()) return@fold
                                    pageFetches++
                                    songs += page.items.mapNotNull { it.toPlaylistSong() }
                                    offset += page.items.size
                                }
                            }
                            listed = true
                        } finally {
                            // Loading stopped early (no connection, a failed page, or the screen was
                            // left): keep every row loaded so far for offline use.
                            if (!listed && cached == null && songs.size > savedCount && current()) {
                                val loaded = songs.toList()
                                HomeCache.saveListIfLatest(listKey, ticket) {
                                    feedCache.savePartialPlaylistSongs(accountKey, playlistId, loaded)
                                }
                            }
                        }
                        if (!visible()) return@fold
                        val finalSongs = songs.toList()
                        val head = first.items.firstOrNull()
                        val newSig = "${first.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                        // The refresh time is recorded only after the list itself was written.
                        val kept = HomeCache.completeList(
                            context, accountKey, generation, listKey, ticket,
                            save = {
                                if (feedCache.savePlaylistSongs(accountKey, playlistId, finalSongs)) {
                                    feedCache.savePlaylistMeta(accountKey, playlistId, System.currentTimeMillis(), newSig, true)
                                }
                            },
                            publishMemory = {
                                HomeCache.playlistSongs[playlistId] = finalSongs
                                HomeCache.markComplete("playlist:$playlistId", finalSongs)
                            },
                        )
                        // A superseded fetch shows nothing, so an older list never replaces a newer one on screen.
                        if (!kept && !(accountKey.isBlank() && visible() && HomeCache.isLatestFetch(listKey, ticket))) return@fold
                        emit(Response.Success(finalSongs))
                        Log.i("SpotishitCache", "playlistSongs($playlistId) refreshed: cache=${if (cached != null) "stale" else "miss"} items=${finalSongs.size} pageFetches=$pageFetches sig=$newSig")
                    },
                    onFailure = {
                        Log.e("Api", "getPlaylistSongs failed", it)
                        if (cached == null) emit(Response.Error(it.message ?: "error"))
                    },
                )
            } finally {
                HomeCache.finishListFetch(listKey, ticket)
            }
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
     * Puts the local shortcuts at the head of [entries], dropping any rows
     * that use the same ids so the list never shows duplicates.
     */
    fun withLibraryShortcuts(entries: List<LibraryEntry>): List<LibraryEntry> {
        val shortcuts = setOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID, HomeCache.CACHED_ID)
        return libraryShortcuts() + entries.filterNot { it.spotifyId in shortcuts }
    }

    suspend fun getLibrary(force: Boolean = false): Flow<Response<List<LibraryEntry>>> {
        offlineFlow<Response<List<LibraryEntry>>>("getLibrary")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            val stored = feedCache.library(accountKey)
            val storedVisible = withLibraryShortcuts(stored.orEmpty())
            // The saved library is shown only while the account it was read for is still current;
            // otherwise only the shortcuts, which hold no account data, are shown.
            val shown = publish(accountKey, generation) { HomeCache.library = storedVisible }
            val cached = stored.takeIf { shown }
            val visibleCached = if (shown) storedVisible else withLibraryShortcuts(emptyList())
            emit(Response.Success(visibleCached))
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            val merged = libraryRefresh.load(accountKey, force, { entries ->
                if (publish(accountKey, generation) { HomeCache.library = entries }) {
                    feedCache.saveLibrary(accountKey, entries)
                }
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
        // The pages are read by offset, so an entry added or moved while they are read can be
        // listed twice. Each entry is kept once; the Library list keys its rows by this id.
        return withLibraryShortcuts((playlists + albums).distinctBy { it.spotifyId })
    }

    /**
     * The Canvas video URL of a track, or null when the track has none. Answers, including a
     * confirmed absence, are kept in [CanvasUrlCache.shared]. A failed lookup throws
     * [java.io.IOException] and is not kept, so the next lookup asks again. A Canvas that is a
     * still picture rather than a video counts as none ([CanvasUrlCache.isVideo]).
     */
    suspend fun getCanvasUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        return CanvasUrlCache.shared.lookup(trackId) {
            if (!SpotifyTokenProvider.ensureToken(context)) {
                throw java.io.IOException("canvas($trackId): no access token")
            }
            Spotify.canvasUrl(trackId)?.takeIf { CanvasUrlCache.isVideo(it) }
        }
    }

    /**
     * The Liked Songs list of the signed-in account. The cached snapshot is emitted
     * first, with confirmed removals applied, then each library page as it arrives.
     * Like changes that Spotify has confirmed (see [ConfirmedLikeStore]) and like choices
     * that still wait to be sent (see [LikeQueue]; SpotifySync.likeChanges) are applied to
     * every emission, so an older snapshot or page cannot bring back a song whose
     * removal was confirmed or is still waiting, however long it waits. When every
     * page has arrived, the liked preference is reconciled with the list.
     */
    suspend fun getLikedSongs(): Flow<Response<List<SongsModel>>> {
        offlineFlow<Response<List<SongsModel>>>("getLikedSongs")?.let { return it }
        return flow {
            val accountKey = accountCacheKey()
            val generation = HomeCache.generation()
            fun current() = HomeCache.isCurrent(context, accountKey, generation)
            val cached = HomeCache.readCurrent(context, accountKey, generation, { HomeCache.likedSongs ?: feedCache.likedSongs(accountKey) }) {
                if (HomeCache.likedSongs == null) HomeCache.likedSongs = it
            }
            if (cached != null) {
                emit(Response.Success(applyConfirmedCached(cached, accountKey)))
            } else {
                emit(Response.Loading())
            }
            val now = System.currentTimeMillis()
            val lastUpdated = feedCache.likedSongsUpdatedAtMs(accountKey)
            val staleDurations = cached != null && HomeCache.durationsMissing(cached)
            if (cached != null && !staleDurations && lastUpdated > 0L && (now - lastUpdated) in 0..HomeCache.LIST_FRESHNESS_WINDOW_MS) {
                Log.i("SpotishitCache", "likedSongs revisit within freshness window (${now - lastUpdated}ms): cache=hit items=${cached.size} pageFetches=0")
                return@flow
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) {
                if (cached == null) emit(Response.Error("Spotify not authenticated"))
                return@flow
            }
            val listKey = HomeCache.LIKED_LIST_KEY
            if (cached != null && !staleDurations) {
                val seen = HomeCache.listTicket()
                val probe = catalogRequest { Spotify.likedSongs(limit = 1, offset = 0) }.getOrNull()
                    ?: return@flow
                val head = probe.items.firstOrNull()
                val probeSig = "${probe.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                val cachedSig = feedCache.likedSongsSignature(accountKey)
                val headMatchesCached = cached.firstOrNull()?.spotifyTrackId == head?.track?.id.orEmpty()
                if (cached.size == probe.total && ((cachedSig.isNotBlank() && probeSig == cachedSig) || headMatchesCached)) {
                    HomeCache.saveProbeIfQuiet(context, accountKey, generation, listKey, seen) {
                        feedCache.saveLikedSongsMeta(accountKey, System.currentTimeMillis(), probeSig)
                    }
                    Log.i("SpotishitCache", "likedSongs background probe unchanged (sig=$probeSig): cache=hit items=${cached.size} pageFetches=0")
                    return@flow
                }
            }
            // Only the newest running fetch of Liked Songs changes it (see getPlaylistSongs).
            val ticket = HomeCache.startListFetch(listKey)
            try {
                catalogRequest { Spotify.likedSongs(limit = 50) }.fold(
                    onSuccess = { first ->
                        if (!current()) return@fold
                        var pageFetches = 1
                        val songs = first.items.map { it.track.toSongModel().copy(addedAt = isoToEpochMillis(it.addedAt)) }.toMutableList()
                        rememberLikedIds(songs, accountKey, generation, listKey, ticket)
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
                            // The first page only fills an empty place or extends a shorter list, as
                            // the stored copy does (see FeedSnapshotCache.savePartialLikedSongs).
                            val shown = publishPartialLiked(accountKey, generation, listKey, ticket, firstPage)
                            // Shown before the checkpoint is written, so a slow write cannot delay the
                            // rows past an account change.
                            if (shown) emit(Response.Success(firstPage))
                            // Stored as incomplete until the whole list has been loaded and saved below.
                            if (current()) {
                                HomeCache.saveListIfLatest(listKey, ticket) { feedCache.savePartialLikedSongs(accountKey, firstPage) }
                            }
                        }
                        var complete = songs.size >= first.total
                        var offset = songs.size
                        while (!complete && offset > 0 && !NetworkNotice.isPoorOrOffline(context)) {
                            val page = catalogRequest { Spotify.likedSongs(limit = 50, offset = offset) }.getOrNull()
                            if (page == null || page.items.isEmpty() || !current()) break
                            pageFetches++
                            val pageModels = page.items.map { it.track.toSongModel().copy(addedAt = isoToEpochMillis(it.addedAt)) }
                            rememberLikedIds(pageModels, accountKey, generation, listKey, ticket)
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
                                val shown = publishPartialLiked(accountKey, generation, listKey, ticket, merged)
                                if (shown) emit(Response.Success(merged))
                                if (pageFetches % LIKED_CHECKPOINT_PAGES == 0 && current()) {
                                    HomeCache.saveListIfLatest(listKey, ticket) { feedCache.savePartialLikedSongs(accountKey, merged) }
                                }
                            }
                        }
                        if (!complete && cached == null && pageFetches > 1 && pageFetches % LIKED_CHECKPOINT_PAGES != 0 && current()) {
                            val loaded = mergeWithConfirmed(songs.toList(), cached, accountKey)
                            HomeCache.saveListIfLatest(listKey, ticket) { feedCache.savePartialLikedSongs(accountKey, loaded) }
                        }
                        if (complete && current()) {
                            val listed = mergeWithConfirmed(songs.toList(), cached, accountKey)
                            val head = first.items.firstOrNull()
                            val newSig = "${first.total}:${head?.track?.id.orEmpty()}:${head?.addedAt.orEmpty()}"
                            val freshIds = songs.mapTo(HashSet()) { it.id.toString() }
                            // The list, its refresh time and the liked preference change together, and
                            // only for the newest fetch of the account that started it: a superseded
                            // fetch, or one that finishes after another account signed in, changes none
                            // of them. The refresh time is recorded only after the list was written.
                            val kept = HomeCache.completeList(
                                context, accountKey, generation, listKey, ticket,
                                save = {
                                    if (feedCache.saveLikedSongs(accountKey, listed)) {
                                        feedCache.saveLikedSongsMeta(accountKey, System.currentTimeMillis(), newSig)
                                    }
                                },
                                publishMemory = {
                                    HomeCache.likedSongs = listed
                                    HomeCache.markComplete(HomeCache.LIKED_LIST, listed)
                                },
                            )
                            // A superseded fetch shows nothing, so an older list never replaces a newer one on screen.
                            if (!kept) return@fold
                            emit(Response.Success(listed))
                            // The confirmed likes of this account follow the list outside the account
                            // lock; they are stored under its key. The liked preference, which the
                            // whole app reads, is reconciled under the lock only while the account
                            // that loaded the list is still signed in.
                            ConfirmedLikeStore.confirm(context, accountKey, freshIds)
                            val keep = listed.mapTo(HashSet()) { it.id.toString() }
                            SpotifySync.likeChanges(context, accountKey)
                                .values.filter { it.saved }.mapTo(keep) { it.songId }
                            val stale = staleLikedSongIds(context, keep)
                            if (stale.isNotEmpty()) {
                                HomeCache.publishIfNewestComplete(context, accountKey, generation, listKey, ticket) {
                                    removeLikedSongIdsQuietly(context, stale)
                                }
                            }
                            Log.i("SpotishitCache", "likedSongs refreshed: cache=${if (cached != null) "stale" else "miss"} items=${listed.size} pageFetches=$pageFetches sig=$newSig")
                        }
                    },
                    onFailure = {
                        Log.e("Api", "getLikedSongs failed", it)
                        if (cached == null) emit(Response.Error(it.message ?: "error"))
                    },
                )
            } finally {
                HomeCache.finishListFetch(listKey, ticket)
            }
        }
    }

    /**
     * Stores the liked preference of [songs], except songs whose confirmed removal is still
     * recent. Only the newest fetch of Liked Songs for the signed-in account changes it.
     */
    private fun rememberLikedIds(songs: List<SongsModel>, accountKey: String, generation: Long, listKey: String, ticket: Long) {
        val recent = SpotifySync.likeChanges(context, accountKey)
        // Read before the lock, which then covers only the preference write.
        val ids = songs.map { it.id.toString() }
            .filter { recent[it]?.saved != false && !com.music.spotui.data.preferences.isSongLiked(context, it) }
        if (ids.isEmpty()) return
        var added: List<String> = emptyList()
        // One preference write under the lock; listeners are told after it is released.
        HomeCache.publish(context, accountKey, generation, listKey, ticket) {
            added = com.music.spotui.data.preferences.addLikedSongIdsQuietly(context, ids)
        }
        // Screens are not told about likes of an account that was replaced meanwhile.
        if (added.isEmpty() || !HomeCache.isCurrent(context, accountKey, generation)) return
        added.forEach { com.music.spotui.play.LikeBus.changed(context, it, true) }
    }

    /** A cached snapshot with the confirmed removals of [accountKey] applied. */
    private fun applyConfirmedCached(cached: List<SongsModel>, accountKey: String): List<SongsModel> =
        ConfirmedLikeRules.applyCached(
            cached,
            SpotifySync.likeChanges(context, accountKey),
        ) { it.id.toString() }

    /**
     * A fresh list merged with the cached copy (through the connected provider, when
     * one is present) and then with the confirmed like changes of [accountKey].
     */
    private fun mergeWithConfirmed(fresh: List<SongsModel>, cached: List<SongsModel>?, accountKey: String): List<SongsModel> =
        ConfirmedLikeRules.applyFresh(
            mergeLikedSongs(fresh, cached),
            cached,
            SpotifySync.likeChanges(context, accountKey),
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
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(context, accountKey, generation, { feedCache.account(accountKey) })
            if (cached != null) {
                emit(Response.Success(cached))
            } else {
                emit(Response.Loading())
            }
            if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
            var errorMessage = "Spotify not authenticated"
            val account = accountRefresh.load(accountKey, force, {
                HomeCache.saveAccount(context, accountKey, generation, it)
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
            val generation = HomeCache.generation()
            val cached = HomeCache.readCurrent(
                context, accountKey, generation,
                { HomeCache.playlists[playlistId] ?: feedCache.playlist(accountKey, playlistId) },
            ) { if (HomeCache.playlists[playlistId] == null) HomeCache.playlists[playlistId] = it }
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
                    // Shown while the session is unchanged, also without an account (a public
                    // playlist opened while signed out); kept only for the signed-in account.
                    if (!HomeCache.isUnchanged(context, accountKey, generation)) return@fold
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
                        ownerImageUri = p.owner?.image?.takeIf { it.isNotBlank() }
                            ?: cached?.ownerImageUri.orEmpty(),
                    )
                    if (publish(accountKey, generation) { HomeCache.playlists[playlistId] = model }) {
                        feedCache.savePlaylist(accountKey, playlistId, model)
                    }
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
