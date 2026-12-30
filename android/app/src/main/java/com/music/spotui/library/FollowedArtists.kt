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

package com.music.spotui.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.View
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SnapshotEdits
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.preferences.addFollowedArtist
import com.music.spotui.data.preferences.followedArtistIds
import com.music.spotui.data.preferences.removeFollowedArtist
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import java.util.function.Consumer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Which artists the signed-in account follows: the one state that every Follow button shows and
 * changes (Now Playing, the artist sheet, artist pages, Previews and the Library).
 *
 * It is filled from the followed artists stored with the Library, from Spotify's answer for single
 * artists ([look]) and from the listener's own taps ([set]), which show at once. Without a
 * signed-in account the choices are only kept on the phone. Everything here is used on the main
 * thread and belongs to one account; it is forgotten when another account signs in.
 */
object FollowedArtists {
    private const val TAG = "SpotishitFollows"

    /** How long Spotify's answer for an artist is used before it is asked again. */
    internal const val FRESH_MS = 5 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sending = Mutex()

    private val _states = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** Whether an artist is followed, by artist id. An artist that is missing here was not looked up yet. */
    val states: StateFlow<Map<String, Boolean>> = _states

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Sends a value each time Spotify confirmed that an artist is followed, or no longer followed. */
    val changes: SharedFlow<Unit> = _changes

    /** When each artist was last asked for, and when the listener last changed it. */
    private val askedAt = HashMap<String, Long>()
    private val changedAt = HashMap<String, Long>()

    /** The account data generation the states belong to, or -1 while nothing is loaded. */
    private var generation = -1L

    /** Asks Spotify which of the artists in [uris] are followed; tests replace it. */
    internal var asker: suspend (uris: List<String>) -> Result<List<Boolean>> = Spotify::inLibrary

    /** Sends a change to the account; tests replace it. */
    internal var sender: suspend (uri: String, follow: Boolean) -> Result<Unit> = { uri, follow ->
        if (follow) Spotify.addToLibrary(listOf(uri)) else Spotify.removeFromLibrary(listOf(uri))
    }

    init {
        HomeCache.addRetireListener(Runnable { scope.launch { forget() } })
    }

    /** True when the artist is known to be followed. */
    @JvmStatic
    fun follows(artistId: String): Boolean = _states.value[artistId] == true

    /** Whether the artist is followed, now and after every change. */
    fun followed(artistId: String): Flow<Boolean> = states.map { it[artistId] == true }.distinctUntilChanged()

    /** Calls [show] with whether the artist is followed, now and after every change, while [view] is attached. */
    @JvmStatic
    fun watch(view: View, artistId: String, show: Consumer<Boolean>) {
        val watcher = object : View.OnAttachStateChangeListener {
            private var job: Job? = null

            override fun onViewAttachedToWindow(v: View) {
                job?.cancel()
                job = scope.launch { followed(artistId).collect(show::accept) }
            }

            override fun onViewDetachedFromWindow(v: View) {
                job?.cancel()
            }
        }
        show.accept(follows(artistId))
        view.addOnAttachStateChangeListener(watcher)
        if (view.isAttachedToWindow) watcher.onViewAttachedToWindow(view)
    }

    /** Asks Spotify about the artists in [artistIds] whose state is not known, or was read a while ago. */
    @JvmStatic
    fun look(context: Context, artistIds: Collection<String>) {
        val app = context.applicationContext
        scope.launch {
            val account = open(app)
            if (account.owner.isBlank()) return@launch
            val now = SystemClock.elapsedRealtime()
            val due = artistIds.filter { id -> id.isNotBlank() && askedAt[id].let { it == null || now - it >= FRESH_MS } }.distinct()
            if (due.isEmpty()) return@launch
            due.forEach { askedAt[it] = now }
            val answer = withContext(Dispatchers.IO) {
                if (SpotifyTokenProvider.ensureToken(app)) asker(due.map(::uri)) else Result.failure(Spotify.SpotifyException(401, "not signed in"))
            }
            if (!HomeCache.isCurrent(app, account.key, account.generation)) return@launch
            answer.onSuccess { followed ->
                // A change the listener made after the question counts more than its answer.
                _states.value += due.zip(followed).filter { (id, _) -> changedAt[id].let { it == null || it < now } }
            }.onFailure {
                Log.w(TAG, "reading ${due.size} artists failed: ${it.message}")
                askedAt -= due.toSet()
            }
        }
    }

    /** Takes over the followed artists of the Library list; what is known of an artist already stays. */
    fun listed(context: Context, artistIds: Collection<String>) {
        val app = context.applicationContext
        scope.launch {
            open(app)
            _states.value = followedStates(artistIds) + _states.value
        }
    }

    /**
     * Follows the artist, or stops following it. Every Follow button shows the change at once; when
     * the account does not accept it, the buttons go back and a notice says so.
     */
    @JvmStatic
    fun set(context: Context, artistId: String, name: String, follow: Boolean) {
        if (artistId.isBlank()) return
        val app = context.applicationContext
        scope.launch {
            val account = open(app)
            keep(app, artistId, name, follow)
            if (account.owner.isBlank()) return@launch
            val sent = sending.withLock {
                // A later tap that took this one back leaves nothing to send.
                if (follows(artistId) != follow) return@launch
                withContext(Dispatchers.IO) {
                    if (SpotifyTokenProvider.ensureToken(app)) sender(uri(artistId), follow) else Result.failure(Spotify.SpotifyException(401, "not signed in"))
                }
            }
            if (!HomeCache.isCurrent(app, account.key, account.generation)) return@launch
            sent.onSuccess {
                changedAt[artistId] = SystemClock.elapsedRealtime()
                SnapshotEdits.followedArtistsChanged()
                _changes.emit(Unit)
            }.onFailure {
                Log.w(TAG, "the change of an artist was not accepted: ${it.message}")
                if (follows(artistId) != follow) return@onFailure
                keep(app, artistId, name, !follow)
                AppNotice.error(Lang.t("Couldn't update your library"))
            }
        }
    }

    /**
     * The account signed in now. When it is not the one the states belong to, they start over with
     * its followed artists stored on the phone.
     */
    private suspend fun open(app: Context): HomeCache.Scope {
        val account = HomeCache.scope(app)
        if (account.generation == generation) return account
        forget()
        generation = account.generation
        val stored = withContext(Dispatchers.IO) {
            if (account.owner.isBlank()) followedArtistIds(app) else HomeCache.storedFollowedArtistIds(app, account.key)
        }
        if (account.generation == generation) _states.value = followedStates(stored) + _states.value
        return account
    }

    private fun keep(app: Context, artistId: String, name: String, follow: Boolean) {
        changedAt[artistId] = SystemClock.elapsedRealtime()
        _states.value += artistId to follow
        // The record on the phone also names the artists whose new releases are announced.
        if (follow) addFollowedArtist(app, artistId, name, HomeCache.scope(app).owner) else removeFollowedArtist(app, artistId)
    }

    private fun followedStates(ids: Collection<String>): Map<String, Boolean> = ids.filter { it.isNotBlank() }.associateWith { true }

    private fun uri(artistId: String) = "spotify:artist:$artistId"

    /** Forgets everything, as when another account signs in. */
    internal fun forget() {
        generation = -1L
        askedAt.clear()
        changedAt.clear()
        _states.value = emptyMap()
    }
}
