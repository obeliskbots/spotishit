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
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import com.metrolist.spotify.Spotify
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.ConfirmedLike
import com.music.spotui.data.preferences.ConfirmedLikeStore
import com.music.spotui.data.preferences.addLikedSongId
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.removeLikedSongId
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Mirrors local library actions to the signed-in Spotify account through the web
 * player token: saving a track or album, following an artist, and editing
 * playlists made here are applied on Spotify as well.
 *
 * Likes and unlikes are stored first and sent by one worker: the heart changes at
 * once, and the change reaches the library through [LikeQueue] (see [setLiked]).
 * The other calls in this object are fire-and-forget; their failures are logged, and where the user took an
 * action in the library a short notice is shown through [LikeBus.failed].
 */
object SpotifySync {

    private const val TAG = "SpotifySync"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * How long one like or unlike request waits for Spotify. A library request
     * normally answers in one or two seconds. A request without an answer in this
     * time counts as one that could not reach the library: the change stays stored
     * and is sent again later (see [LikeQueue.runPass]).
     */
    const val LIKE_TIMEOUT_MS: Long = 10_000L

    /** The wait of [LIKE_TIMEOUT_MS] as used; tests shorten it. */
    @Volatile internal var likeTimeoutMs: Long = LIKE_TIMEOUT_MS

    /** Notice shown when a like change could not be stored or made. The heart shows the last stored choice. */
    const val LIKE_UNAVAILABLE_MESSAGE = "Couldn't update Liked Songs"

    /**
     * Album library states this session changed and Spotify confirmed, by album id. Kept until the
     * account data is retired, so the album page shows the confirmed state before the Library
     * list is read again.
     */
    private val albumSaved = ConcurrentHashMap<String, Boolean>()

    init {
        HomeCache.addRetireListener(Runnable {
            albumSaved.clear()
        })
        // An account change empties the liked state every heart reads; the account signed in now
        // gets its own back at once, and taps of the previous account stop counting as pending.
        HomeCache.addRetireListener(Runnable {
            mainHandler.post { scopePendingTaps(HomeCache.generation()) }
            val app = runCatching { com.music.spotui.MyApplication.instance }.getOrNull() ?: return@Runnable
            restoreHearts(app)
        })
    }

    /**
     * Loads this object, so its account-change listeners are registered before the first account
     * change. Called once at start by [LikeQueue.start].
     */
    internal fun start() = Unit

    /**
     * Fills the liked state every heart reads (the `LikedSongs` preference file, emptied by the
     * account change) for the account signed in now, from its own data on this phone: its stored
     * Liked Songs, its recent confirmed changes and its waiting like changes, where the latest
     * choice wins. Then every like control on screen is set from the file in one step
     * ([LikeBus.reloadAll]). Nothing is shown when another account signed in meanwhile. A
     * later fetch of the list reconciles the file with the library (M43).
     */
    internal fun restoreHearts(app: Context) {
        val account = HomeCache.scope(app)
        scope.launch {
            if (account.key.isNotBlank()) {
                val stored = HomeCache.storedLikedSongIds(app, account.key)
                val recent = ConfirmedLikeStore.load(app, account.key, System.currentTimeMillis())
                val wanted = LikeQueue.wanted(app, account.owner)
                val liked = LinkedHashSet<String>()
                for (id in stored) if (recent[id]?.saved != false) liked += id
                for ((id, change) in recent) if (change.saved) liked += id
                for ((id, choice) in wanted) if (choice) liked += id else liked -= id
                if (liked.isNotEmpty()) {
                    HomeCache.publish(app, account.key, account.generation) {
                        com.music.spotui.data.preferences.addLikedSongIdsQuietly(app, liked)
                    }
                }
            }
            mainHandler.post {
                if (current(app, account)) LikeBus.reloadAll(app)
            }
        }
    }

    /** True while the account [scope] was read for is still signed in and its data was not retired. */
    private fun current(app: Context, scope: HomeCache.Scope): Boolean =
        HomeCache.isCurrent(app, scope.key, scope.generation)

    /**
     * Wraps [onDone] so that a success is reported only while the account in [account] is still
     * signed in when the answer is delivered. A change confirmed for an account that was replaced
     * meanwhile is reported as not made, so the screens of the new account do not show it.
     */
    internal fun reportFor(app: Context, account: HomeCache.Scope, onDone: (Boolean) -> Unit): (Boolean) -> Unit =
        { ok -> onDone(ok && current(app, account)) }

    /**
     * Taps of each local song id that the writer of [LikeQueue] has not stored yet, observable so
     * that a like control can show them as pending for that moment. Written only on the main thread.
     */
    private val unstored = mutableStateMapOf<String, Int>()

    /**
     * The liked state each song showed before the first of its taps that are not stored yet, so a
     * tap that could not be stored shows the last stored choice again. Used only on the main thread.
     */
    private val shownBefore = HashMap<String, Boolean>()

    /**
     * Raised on the main thread when the taps of another account start to count, so the taps of
     * the previous account no longer count as pending and never touch the counters of taps made
     * afterwards (see [scopePendingTaps]).
     */
    private var pendingEpoch = 0

    /**
     * The account data generation ([HomeCache.generation]) whose taps [unstored] and
     * [shownBefore] hold. Used only on the main thread.
     */
    private var pendingGeneration = -1L

    /**
     * Makes the pending taps belong to the account data generation [generation]: when they
     * belonged to an earlier one (another account, or the same account before a language change),
     * they are forgotten. Called on the main thread at each tap and after each account change, so
     * whichever comes first moves them, and the second call changes nothing.
     */
    private fun scopePendingTaps(generation: Long) {
        if (generation == pendingGeneration) return
        pendingGeneration = generation
        pendingEpoch++
        unstored.clear()
        shownBefore.clear()
    }

    /**
     * Forgets the pending taps, as a new process would start, for tests whose main-thread work of
     * an earlier test never ran. Call on the main thread.
     */
    internal fun forgetPendingForTest() {
        pendingGeneration = -1L
        pendingEpoch++
        unstored.clear()
        shownBefore.clear()
    }

    /** True while a like or unlike of [songId] (a local song id) waits to be stored. */
    fun isLikePending(songId: String): Boolean = (unstored[songId] ?: 0) > 0

    /**
     * Likes or unlikes a track. Call this from the main thread.
     *
     * The heart shows the new state at once, and the change is written to [LikeQueue] by its
     * writer thread, in the order of the taps, under the account signed in now. The queue's worker
     * sends it to that account's library: at once when the phone is online, or later when it
     * could not reach the library (see [LikeQueue.runPass]). There is no other path to the
     * library, so the last choice is always the one that is sent.
     *
     * [onDone] runs on the main thread with true once the change was stored while the same
     * account is still signed in, and with false otherwise. When the change cannot be stored, the
     * heart shows the last stored choice for the track again, or the state before the taps when
     * none is stored, and [LIKE_UNAVAILABLE_MESSAGE] is shown. A tap without a signed-in
     * account changes nothing and shows the same notice. A song of another engine is kept on this
     * phone ([LikedAdditions]); for any other track without a Spotify id the notice says that it
     * can't be saved. Returns true when the change was handed to the writer.
     *
     * [song] is the row Liked Songs shows while a like waits to be sent.
     */
    @JvmOverloads
    fun setLiked(
        context: Context,
        songId: Int,
        trackId: String,
        liked: Boolean,
        song: SongsModel? = null,
        onDone: (Boolean) -> Unit = {},
    ): Boolean {
        val app = context.applicationContext
        val id = songId.toString()
        // A song of another engine is liked on this phone, with or without an account.
        if (trackId.isBlank() && LikedAdditions.set(app, id, song, liked)) {
            onDone(true)
            return true
        }
        // The account the change is made for, read when the listener asks for it. The stored
        // change, the record of the change and the local heart all belong to that account.
        val account = HomeCache.scope(app)
        val done = reportFor(app, account, onDone)
        if (trackId.isBlank() || account.owner.isBlank() || !current(app, account)) {
            // A song without a catalog id, such as a file of the phone, cannot be saved by any account.
            LikeBus.failed(if (trackId.isBlank()) "This song can't be saved" else LIKE_UNAVAILABLE_MESSAGE)
            onDone(false)
            return false
        }
        scopePendingTaps(account.generation)
        val waiting = unstored[id] ?: 0
        if (waiting == 0) shownBefore[id] = isSongLiked(app, id)
        unstored[id] = waiting + 1
        val epoch = pendingEpoch
        if (liked) addLikedSongId(app, id) else removeLikedSongId(app, id)
        // The state shown before the taps that wait for the writer; the store keeps it as the
        // state before the run of taps unless an entry of the track already holds an earlier one.
        val before = shownBefore[id]
        LikeQueue.put(app, account.owner, id, trackId, liked, before, account.generation, song.takeIf { liked }) { stored, durable ->
            // Kept as a recent change, so a list fetched before it is sent keeps the local state.
            if (stored) holdPending(app, listOf(LikeEntry(account.owner, trackId, id, liked)), account)
            Log.i(TAG, "like change stored=$stored spotify:track:$trackId saved=$liked")
            mainHandler.post { afterStore(app, id, account, epoch, stored, durable, done) }
        }
        return true
    }

    /**
     * Finishes one stored or failed tap of [songId] on the main thread. When it was the song's
     * last tap that waited for the writer, the heart shows [durable], the state the store holds
     * for the track now, or the state before the taps when the store holds none.
     */
    private fun afterStore(
        app: Context,
        songId: String,
        account: HomeCache.Scope,
        epoch: Int,
        stored: Boolean,
        durable: Boolean?,
        done: (Boolean) -> Unit,
    ) {
        val left = (unstored[songId] ?: 1) - 1
        if (epoch != pendingEpoch) {
            // A tap of an account that was replaced meanwhile; its counters were forgotten.
        } else if (left > 0) {
            unstored[songId] = left
        } else {
            unstored.remove(songId)
            val target = durable ?: shownBefore[songId]
            shownBefore.remove(songId)
            if (target != null && current(app, account) && isSongLiked(app, songId) != target) {
                if (target) addLikedSongId(app, songId) else removeLikedSongId(app, songId)
                LikedSongsViewModel.refreshIfActive()
            }
        }
        if (!stored) LikeBus.failed(LIKE_UNAVAILABLE_MESSAGE) else if (current(app, account)) LikedSongsViewModel.refreshIfActive()
        done(stored)
    }

    /**
     * Records the waiting changes [entries] of [account] as recent like changes, in one write, so
     * that a library list fetched before they are sent keeps the local state.
     */
    internal fun holdPending(app: Context, entries: List<LikeEntry>, account: HomeCache.Scope) {
        if (entries.isEmpty() || account.key.isBlank() || !current(app, account)) return
        val now = System.currentTimeMillis()
        ConfirmedLikeStore.recordAll(app, account.key, entries.map { ConfirmedLike(it.songId, it.trackId, it.liked, now) })
    }

    /**
     * Sends a stored change of the account [account]. An answer received after another account
     * signed in may have been sent with that account's token, so it is not attributed; the change
     * stays stored and is sent again when its own account is signed in (sending a state the
     * library already holds has no effect).
     */
    internal suspend fun sendQueuedLike(app: Context, entry: LikeEntry, account: HomeCache.Scope): LikeQueue.Outcome {
        val outcome = sendLike(app, entry.trackId, entry.liked, account)
        if (!current(app, account)) return LikeQueue.Outcome.NOT_SENT
        return outcome
    }

    /**
     * Applies the final answer for one entry of [account] at once, in the order of the sends
     * (M51). [number] is the number of the track's latest tap when the entry was removed (see
     * [LikeQueue.latestTap]).
     *
     * The account's own records follow the answer whether or not the account is still signed in,
     * because they are kept under its key: a confirmation is recorded as a recent change and a
     * confirmed removal is written into its stored Liked Songs list; a refusal forgets the recent
     * change and marks the list for a refresh from the library.
     *
     * The heart then shows the library's state (M50, M53): the entry's wanted state after a
     * confirmation, and after a refusal the state from before the whole run of taps the entry
     * held, never the opposite of the last request. For an entry moved from an earlier build,
     * which has no such state, the stored Liked Songs list decides. The heart is set only while
     * the account is signed in, no tap of the track was stored after the entry was removed and no
     * tap of the song waits for the writer, so an older answer never replaces a newer choice.
     */
    internal fun settled(app: Context, entry: LikeEntry, outcome: LikeQueue.Outcome, number: Long, account: HomeCache.Scope) {
        if (account.key.isBlank()) return
        val shown: Boolean = when (outcome) {
            LikeQueue.Outcome.SENT -> {
                ConfirmedLikeStore.record(app, account.key, ConfirmedLike(entry.songId, entry.trackId, entry.liked, System.currentTimeMillis()))
                if (entry.liked) HomeCache.invalidateLikedSongs(app, account.key)
                else SnapshotEdits.removeLiked(app, account, setOf(entry.songId))
                entry.liked
            }
            LikeQueue.Outcome.REFUSED -> {
                ConfirmedLikeStore.forget(app, account.key, setOf(entry.songId))
                HomeCache.invalidateLikedSongs(app, account.key)
                entry.before ?: (entry.songId in HomeCache.storedLikedSongIds(app, account.key))
            }
            else -> return
        }
        mainHandler.post { showSettled(app, entry, shown, number, account) }
    }

    /** The part of [settled] that sets the heart, on the main thread; see there. */
    private fun showSettled(app: Context, entry: LikeEntry, shown: Boolean, number: Long, account: HomeCache.Scope) {
        if (!current(app, account)) return
        if (LikeQueue.latestTap(entry.account, entry.trackId) != number) return
        if (isLikePending(entry.songId)) return
        LikeQueue.answerShown(entry.account, entry.trackId, number)
        if (isSongLiked(app, entry.songId) == shown) return
        if (shown) addLikedSongId(app, entry.songId) else removeLikedSongId(app, entry.songId)
    }

    /**
     * Refreshes an open Liked Songs screen after one pass of the like worker for [account], while
     * the account is still signed in, and says so when a change was refused. Changes that wait for a
     * connection are sent later without a message, as their hearts show them already. Each answer
     * itself was applied by [settled] when it arrived.
     */
    internal fun afterPass(app: Context, result: LikeQueue.PassResult, account: HomeCache.Scope) {
        if (!current(app, account)) return
        SnapshotEdits.addLiked(app, account, result.sent.mapNotNull { it.song }.asReversed())
        mainHandler.post {
            if (!current(app, account)) return@post
            if (result.sent.isNotEmpty() || result.refused.isNotEmpty()) LikedSongsViewModel.refreshIfActive()
            if (result.refused.isNotEmpty()) {
                com.music.spotui.update.AppNotice.warning(com.music.spotui.stream.Lang.t(LIKE_UNAVAILABLE_MESSAGE))
            }
        }
    }

    /**
     * The like changes of the session [accountKey] that a library list must keep while the
     * library may not show them yet: its recent confirmed changes ([ConfirmedLikeStore]) with
     * its waiting choices ([LikeQueue]) over them, which never expire while they wait (M53).
     */
    internal fun likeChanges(context: Context, accountKey: String): Map<String, ConfirmedLike> {
        val recent = ConfirmedLikeStore.load(context, accountKey, System.currentTimeMillis())
        val owner = HomeCache.ownerOfKey(accountKey)
        if (owner.isBlank()) return recent
        val waiting = LikeQueue.entries(context).filter { it.account == owner }
        if (waiting.isEmpty()) return recent
        val now = System.currentTimeMillis()
        return LinkedHashMap(recent).apply {
            for (entry in waiting) put(entry.songId, ConfirmedLike(entry.songId, entry.trackId, entry.liked, now))
        }
    }

    /** The songs liked in the session [accountKey] that still wait to be sent, the last liked first. */
    internal fun waitingSongs(context: Context, accountKey: String): List<SongsModel> {
        val owner = HomeCache.ownerOfKey(accountKey)
        if (owner.isBlank()) return emptyList()
        return LikeQueue.entries(context).filter { it.account == owner }.mapNotNull { it.song }.asReversed()
    }

    /**
     * Sends one like change to the library of [account]. [LikeQueue.Outcome.SENT] only when
     * Spotify confirmed it, [LikeQueue.Outcome.REFUSED] when Spotify answered that it does not
     * accept the request, and [LikeQueue.Outcome.RETRY] when it could not be reached or asked
     * to wait (see [failureOutcome]); without a token the change is not sent and counts as
     * [LikeQueue.Outcome.RETRY]. Nothing is sent, and [LikeQueue.Outcome.NOT_SENT] is
     * returned, when another account signed in after the change was made; the check follows the
     * token request, so the token is the one of that account.
     */
    private suspend fun sendLike(app: Context, trackId: String, liked: Boolean, account: HomeCache.Scope): LikeQueue.Outcome {
        val uri = "spotify:track:$trackId"
        if (!SpotifyTokenProvider.ensureToken(app)) {
            Log.w(TAG, "no token — $uri saved=$liked not sent")
            return LikeQueue.Outcome.RETRY
        }
        if (!current(app, account)) {
            Log.w(TAG, "account changed — $uri saved=$liked not sent")
            return LikeQueue.Outcome.NOT_SENT
        }
        // A request that gets no answer in time is tried again later, like one without a connection.
        val timeout = likeTimeoutMs
        val result = withTimeoutOrNull(timeout) { librarySender(uri, liked) }
            ?: Result.failure(java.io.InterruptedIOException("no answer within $timeout ms"))
        return result.fold(
            onSuccess = {
                Log.d(TAG, "synced $uri saved=$liked")
                LikeQueue.Outcome.SENT
            },
            onFailure = {
                Log.w(TAG, "failed syncing $uri saved=$liked", it)
                failureOutcome(it)
            },
        )
    }

    /**
     * How a failed library request is treated: an answer with a client error status means that
     * Spotify does not accept the request ([LikeQueue.Outcome.REFUSED]), except a missing or
     * expired sign-in (401), a request time-out (408), an outdated query (412) and a request limit
     * (429). Those, server errors, errors reported inside a successful GraphQL answer and failures
     * without an answer (no connection, a time-out) are tried again later ([LikeQueue.Outcome.RETRY]).
     */
    internal fun failureOutcome(error: Throwable): LikeQueue.Outcome {
        val spotifyError = error as? Spotify.SpotifyException ?: return LikeQueue.Outcome.RETRY
        // An error reported inside a successful GraphQL answer does not say that the request is
        // refused for good (it is often a temporary server error), so it is tried again.
        if (spotifyError.graphQlError) return LikeQueue.Outcome.RETRY
        val status = spotifyError.statusCode
        return if (status in 400..499 && status !in RETRY_STATUSES) LikeQueue.Outcome.REFUSED else LikeQueue.Outcome.RETRY
    }

    private val RETRY_STATUSES = setOf(401, 408, 412, 429)

    /** The request that saves a track to the library or removes it; tests replace it. */
    @Volatile
    internal var librarySender: suspend (uri: String, liked: Boolean) -> Result<Unit> = { uri, liked ->
        if (liked) Spotify.addToLibrary(listOf(uri)) else Spotify.removeFromLibrary(listOf(uri))
    }

    /**
     * Saves or removes [album] in the Spotify library. [onDone] runs on the main thread with true
     * once Spotify confirmed the change, and with false when there is no sign-in or the request
     * failed. A confirmed change is also applied to the in-memory Library list, and the shared
     * library result is ended so the Library page reads the account again.
     */
    fun setAlbumSaved(context: Context, album: LibraryEntry, saved: Boolean, onDone: (Boolean) -> Unit = {}) {
        val id = album.spotifyId
        if (id.isBlank()) {
            onDone(false)
            return
        }
        val app = context.applicationContext
        val account = HomeCache.scope(app)
        scope.launch {
            val uri = "spotify:album:$id"
            val ok = if (!SpotifyTokenProvider.ensureToken(app)) {
                Log.w(TAG, "no token — skipped syncing $uri saved=$saved")
                false
            } else {
                val result = if (saved) Spotify.addToLibrary(listOf(uri)) else Spotify.removeFromLibrary(listOf(uri))
                result.fold(
                    onSuccess = { Log.d(TAG, "synced $uri saved=$saved"); true },
                    onFailure = { Log.w(TAG, "failed syncing $uri saved=$saved", it); false },
                )
            }
            if (ok && current(app, account)) {
                albumSaved[id] = saved
                SnapshotEdits.editLibrary(app, account, added = id.takeIf { saved }) { entries ->
                    val rest = entries.filterNot { !it.isPlaylist && it.spotifyId == id }
                    // The account lists the playlists first, then the albums, the newest of them first.
                    val at = rest.indexOfLast { it.isPlaylist } + 1
                    if (saved) rest.take(at) + album + rest.drop(at) else rest
                }
                SnapshotEdits.libraryChanged()
            }
            mainHandler.post { onDone(ok && current(app, account)) }
        }
    }

    /**
     * Whether the album [albumId] is in the Spotify library: the confirmed change of this session
     * when there is one, otherwise the loaded Library list. Null when neither is known.
     */
    fun isAlbumSaved(albumId: String): Boolean? {
        if (albumId.isBlank()) return null
        albumSaved[albumId]?.let { return it }
        val library = HomeCache.library ?: return null
        return library.any { !it.isPlaylist && it.spotifyId == albumId }
    }

    /**
     * Asks Spotify whether the album [albumId] is in the library when [isAlbumSaved] cannot tell,
     * and calls [onKnown] on the main thread with the answer.
     */
    fun lookUpAlbum(context: Context, albumId: String, onKnown: (Boolean) -> Unit) {
        if (albumId.isBlank() || isAlbumSaved(albumId) != null) return
        val app = context.applicationContext
        val account = HomeCache.scope(app)
        scope.launch {
            if (!SpotifyTokenProvider.ensureToken(app)) return@launch
            val saved = Spotify.inLibrary(listOf("spotify:album:$albumId"))
                .onFailure { Log.w(TAG, "reading album $albumId failed: ${it.message}") }.getOrNull()?.single() ?: return@launch
            mainHandler.post {
                // A change confirmed since the question counts more than its answer.
                if (current(app, account)) onKnown(isAlbumSaved(albumId) ?: saved)
            }
        }
    }
}
