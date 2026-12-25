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
import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.Podcasts
import com.music.spotui.stream.Lang
import com.music.spotui.ui.screens.HomeFacets
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide in-memory copy of the account data, and the checks that keep the data of one
 * account from being shown or stored for another. [Api] and the profile header share it.
 *
 * Every change of the data runs under one lock, together with a check of the account key and of
 * the generation that the change read before it started ([publish]). Changes the listener makes to
 * a list go through [SnapshotEdits].
 */
object HomeCache {
    const val LIKED_SONGS_ID = "liked-songs"
    const val DOWNLOADS_ID = "downloaded-offline"
    /** Id of the shortcut that lists songs the playback cache can play without a connection. */
    const val CACHED_ID = "cached-offline"
    /** Id of the shortcut that lists the songs in Google Drive, on the Library page only. */
    const val DRIVE_ID = "google-drive"

    /** The requests that callers share while they run, and for a while after that. */
    internal val shared = SharedRequests()

    /** Changes whenever the account data is cleared (sign-in, sign-out, account switch). */
    private val generation = AtomicLong()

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

    /** Held while the songs of a stored playlist are read (see [storedPlaylistSongs]). */
    private val playlistReadLock = Any()

    /**
     * The songs of a playlist from memory or, when it holds none, from the offline catalog;
     * memory then holds them. An opening page and its refresh ask for the same songs at the
     * same moment: the second one waits and receives the list the first one read.
     */
    internal fun storedPlaylistSongs(context: Context, accountKey: String, observed: Long, playlistId: String): List<SongsModel>? =
        synchronized(playlistReadLock) {
            readCurrent(
                context, accountKey, observed,
                // After a restart the restored queue often holds these same songs.
                { playlistSongs[playlistId] ?: persistent(context).playlistSongs(accountKey, playlistId)?.let(SongPlayer::asQueued) },
            ) { if (playlistSongs[playlistId] == null) playlistSongs[playlistId] = it }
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
        if (listKey != null && !tickets.isLatest(listKey, ticket)) return false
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
        Lang.onScopeChanged = Lang.ScopeListener { app -> scopedAccountKey(app) }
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

    /** The running loads of each track list. Guarded by [sessionLock]. */
    private val tickets = ListTickets()
    /** Taken by every write of a stored list, before [sessionLock]. */
    private val listWriteLock = Any()
    internal const val LIKED_LIST_KEY = "likedSongs"

    /**
     * Registers a new fetch of [listKey] and returns its ticket. While it runs, older fetches
     * of the same list stop changing it. Every ticket must be returned through
     * [finishListFetch], whatever the outcome of the fetch.
     */
    internal fun startListFetch(listKey: String): Long = synchronized(sessionLock) { tickets.start(listKey) }

    /** The ticket most recently handed out; a probe reads it before it starts (see [saveProbeIfQuiet]). */
    internal fun listTicket(): Long = synchronized(sessionLock) { tickets.newest }

    /** How many lists the start record holds; for tests. */
    internal fun listStartsHeldForTest(): Int = synchronized(sessionLock) { tickets.startsHeld }

    /** See [ListTickets.isLatest]. */
    internal fun isLatestFetch(listKey: String, ticket: Long): Boolean =
        synchronized(sessionLock) { tickets.isLatest(listKey, ticket) }

    /** Returns [ticket] once its fetch has ended, successfully or not. */
    internal fun finishListFetch(listKey: String, ticket: Long) {
        synchronized(sessionLock) { tickets.finish(listKey, ticket) }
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
            tickets.isLatest(listKey, ticket) && isCurrent(context, accountKey, observed)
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
            if (!tickets.isNewerThanCompleted(listKey, ticket)) return false
            if (memoryKey != accountKey) {
                if (memoryKey != null) dropMemoryLocked()
                memoryKey = accountKey
            }
            publishMemory()
            tickets.markCompleted(listKey, ticket)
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
        if (!isCurrent(context, accountKey, observed) || !tickets.isNewestCompleted(listKey, ticket)) return false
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
            tickets.isQuietSince(listKey, seen)
        }
        if (!quiet || !isCurrent(context, accountKey, observed)) return false
        save()
        true
    }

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

    /**
     * Forgets the offline catalog instance, so the next use opens the files folder of the
     * current application; for tests, which get a new folder for each test.
     */
    internal fun forgetCatalogForTest() {
        synchronized(this) { persistentCache = null }
    }

    /** The folder of the offline catalogs of all accounts. */
    internal fun catalogFolder(app: Context): File = File(app.filesDir, "feed_snapshot")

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
                catalogFolder(app),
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
        val savedFacets = HomeFacets.readStored(cache, key)
        publish(context, key, observed) {
            if (home == null) home = savedHome
            if (albums == null) albums = savedAlbums
            if (artists == null) artists = savedArtists
            if (library == null) library = savedLibrary
            if (account == null) account = savedAccount
            if (likedSongs == null) likedSongs = savedLiked
            HomeFacets.restoreStored(savedFacets)
        }
    }

    /** Callbacks run after the account data was retired; see [addRetireListener]. */
    private val retireListeners = CopyOnWriteArrayList<Runnable>()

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
     * ([HomeFacets]) and the followed podcasts in memory
     * ([Podcasts]; their stored copy is kept per account). A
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
        HomeFacets.clear()
        Podcasts.forgetAccount(context)
    }

    /**
     * Empties the app-wide liked state that every heart reads (the `LikedSongs` preference
     * file), which holds the signed-in account's Liked Songs only. The account signed in next
     * fills it again from its own Liked Songs (see [LikedSongs]). The change is made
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

    /** The ids of the followed artists stored for [accountKey] with its Library. Reads from disk. */
    internal fun storedFollowedArtistIds(context: Context, accountKey: String): List<String> =
        if (accountKey.isBlank()) emptyList()
        else persistent(context).followedArtists(accountKey)?.map { it.id }.orEmpty()

    /** Runs [block] under the lock that guards the account data; used by [ProfileCache]. */
    internal fun <T> underAccountLock(block: () -> T): T = synchronized(sessionLock) { block() }

    /** Runs [block], which changes stored lists, while no other write of a stored list runs. */
    internal fun <T> underListLock(block: () -> T): T = synchronized(listWriteLock) { block() }

    /**
     * Retires the in-memory account data (see [retireAccount]). The offline catalog keeps
     * each account's folder (see [FeedSnapshotCache]).
     */
    fun clear() {
        retireAccount(null)
    }

    /** Ends every running list fetch and shared request; their results are no longer kept. */
    private fun endFetchesLocked() {
        tickets.clear()
        shared.invalidate()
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
        Lang.prime(context)
        return Lang.scope(raw)
    }
}
