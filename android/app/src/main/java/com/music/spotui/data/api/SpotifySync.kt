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
import com.music.spotui.data.preferences.ConfirmedLike
import com.music.spotui.data.preferences.ConfirmedLikeStore
import com.music.spotui.data.preferences.addLikedSongId
import com.music.spotui.data.preferences.removeLikedSongId
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Mirrors local library actions to the signed-in Spotify account through the web
 * player token: saving a track or album, following an artist, and editing
 * playlists made here are applied on Spotify as well.
 *
 * Likes and unlikes are confirm-first: the local liked state changes only after
 * Spotify has confirmed the request (see [setLiked]). The other calls in this
 * object are fire-and-forget; their failures are logged, and where the user took an
 * action in the library a short notice is shown through [LikeBus.failed].
 */
object SpotifySync {

    private const val TAG = "SpotifySync"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * How long a like or unlike waits for Spotify before it is treated as not
     * applied. A library request normally answers in one or two seconds. Ten seconds
     * is long enough to cover a slow connection and short enough that the heart does
     * not stay pending for long; the user then sees the failure notice and the state
     * is unchanged.
     */
    const val LIKE_TIMEOUT_MS: Long = 10_000L

    /** Notice shown when a like change could not be confirmed. The local state is unchanged. */
    const val LIKE_UNAVAILABLE_MESSAGE = "Spotify unavailable. Liked Songs wasn't changed."

    /** Track ids per playlist id, filled by [playlistTrackIds] and kept for the app session. */
    private val membershipCache = ConcurrentHashMap<String, MutableSet<String>>()

    /**
     * Like changes waiting for Spotify, keyed by the local song id, holding the state
     * being sent. It is observable so that a like control can show its pending state.
     * It is written only on the main thread.
     */
    private val pendingLikes = mutableStateMapOf<String, Boolean>()

    /** True while a like or unlike of [songId] (a local song id) is waiting for Spotify. */
    fun isLikePending(songId: String): Boolean = pendingLikes.containsKey(songId)

    /**
     * Likes or unlikes a track on Spotify and changes the local liked state only after
     * Spotify confirms it. Call this from the main thread.
     *
     * While the request is pending, the song's like controls show a pending state, and
     * further calls for the same song return false without sending anything. A failed
     * request, a missing Spotify session, no network, an error response or no answer
     * within [LIKE_TIMEOUT_MS] leaves the local state unchanged and shows
     * [LIKE_UNAVAILABLE_MESSAGE]. A track without a Spotify id cannot be sent and is
     * treated the same way.
     *
     * Returns true when the request was started. [onDone] runs on the main thread with
     * true when the change was confirmed and applied, and with false when it was not.
     */
    @JvmOverloads
    fun setLiked(
        context: Context,
        songId: Int,
        trackId: String,
        liked: Boolean,
        onDone: (Boolean) -> Unit = {},
    ): Boolean {
        val app = context.applicationContext
        val id = songId.toString()
        return LikeChanges(
            scope = scope,
            timeoutMs = LIKE_TIMEOUT_MS,
            pending = pendingLikes,
            remote = { track, state -> sendLike(app, track, state) },
            persist = { song, track, state -> recordConfirmedLike(app, song, track, state) },
            onMain = { block -> mainHandler.post { block() } },
            apply = { song, state ->
                if (state) addLikedSongId(app, song) else removeLikedSongId(app, song)
                LikedSongsViewModel.refreshIfActive()
            },
            unavailable = { LikeBus.failed(LIKE_UNAVAILABLE_MESSAGE) },
        ).start(id, trackId, liked, onDone)
    }

    /** Sends one like change to the library. Returns true only when Spotify confirmed it. */
    private suspend fun sendLike(app: Context, trackId: String, liked: Boolean): Boolean {
        val uri = "spotify:track:$trackId"
        if (!SpotifyTokenProvider.ensureToken(app)) {
            Log.w(TAG, "no token — $uri saved=$liked not sent")
            return false
        }
        val result =
            if (liked) Spotify.addToLibrary(listOf(uri))
            else Spotify.removeFromLibrary(listOf(uri))
        return result.fold(
            onSuccess = {
                Log.d(TAG, "synced $uri saved=$liked")
                true
            },
            onFailure = {
                Log.w(TAG, "failed syncing $uri saved=$liked", it)
                false
            },
        )
    }

    /**
     * Records a confirmed like change and, for a removal, writes the removal into the
     * cached Liked Songs snapshot so that the song stays hidden after the recent-change
     * entry expires.
     */
    private fun recordConfirmedLike(app: Context, songId: String, trackId: String, liked: Boolean) {
        val account = Api.HomeCache.accountCacheKey(app)
        if (account.isBlank()) return
        ConfirmedLikeStore.record(
            app,
            account,
            ConfirmedLike(songId, trackId, liked, System.currentTimeMillis()),
        )
        if (!liked) {
            Api.HomeCache.removeLikedFromSnapshot(app, account, songId)
        } else {
            Api.HomeCache.invalidateLikedSongs(app)
        }
    }

    /** Saves or removes an album in the Spotify library. */
    fun setAlbumSaved(context: Context, albumId: String, saved: Boolean) =
        setSaved(context, albumId, "spotify:album:$albumId", saved)

    /** Follows or unfollows an artist on Spotify. */
    fun setArtistFollowed(context: Context, artistId: String, followed: Boolean) =
        setSaved(context, artistId, "spotify:artist:$artistId", followed)

    private fun setSaved(context: Context, id: String, uri: String, saved: Boolean) {
        if (id.isBlank()) return
        val app = context.applicationContext
        scope.launch {
            if (!SpotifyTokenProvider.ensureToken(app)) {
                Log.w(TAG, "no token — skipped syncing $uri saved=$saved")
                return@launch
            }
            val result =
                if (saved) Spotify.addToLibrary(listOf(uri))
                else Spotify.removeFromLibrary(listOf(uri))
            result.fold(
                onSuccess = { Log.d(TAG, "synced $uri saved=$saved") },
                onFailure = {
                    Log.w(TAG, "failed syncing $uri saved=$saved", it)
                },
            )
        }
    }

    /**
     * Adds a track to one of the user's playlists on Spotify. [onDone] receives
     * true when the request succeeded. It receives false when either id is blank
     * or when the request fails, and the failure is reported to the user.
     */
    fun addTrackToPlaylist(
        context: Context,
        playlistId: String,
        trackId: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (playlistId.isBlank() || trackId.isBlank()) {
            onDone(false)
            return
        }
        val app = context.applicationContext
        scope.launch {
            val ok = SpotifyTokenProvider.ensureToken(app) &&
                Spotify.addTracksToPlaylist(playlistId, listOf("spotify:track:$trackId")).isSuccess
            if (ok) {
                membershipCache[playlistId]?.add(trackId)
                Api.HomeCache.invalidatePlaylist(app, playlistId)
            }
            if (!ok) {
                LikeBus.failed("Could not add the track to that playlist")
                Log.w(TAG, "failed adding track $trackId to playlist $playlistId")
            }
            onDone(ok)
        }
    }

    /**
     * Removes every occurrence of a track from one of the user's playlists on
     * Spotify. The playlist-scoped item ids are looked up first. [onDone] receives
     * true when at least one occurrence was removed.
     */
    fun removeTrackFromPlaylist(
        context: Context,
        playlistId: String,
        trackId: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (playlistId.isBlank() || trackId.isBlank()) {
            onDone(false)
            return
        }
        val app = context.applicationContext
        scope.launch {
            if (!SpotifyTokenProvider.ensureToken(app)) {
                onDone(false)
                return@launch
            }
            val uri = "spotify:track:$trackId"
            val refs = Spotify.playlistTracks(playlistId, limit = 100).getOrNull()
                ?.items.orEmpty()
                .filter { it.track?.id == trackId || it.track?.uri == uri }
                .mapNotNull { pt -> pt.uid?.let { Spotify.PlaylistItemRef(uri = uri, uid = it) } }
            val ok = refs.isNotEmpty() &&
                Spotify.removeTracksFromPlaylist(playlistId, refs).isSuccess
            if (ok) {
                membershipCache[playlistId]?.remove(trackId)
                Api.HomeCache.removeTrackFromPlaylistSnapshot(app, playlistId, trackId)
            }
            if (!ok) Log.w(TAG, "failed removing track $trackId from playlist $playlistId")
            onDone(ok)
        }
    }

    /**
     * Creates a playlist on Spotify and, when [trackId] is not blank, adds that
     * track to it. [onDone] receives true when the playlist was created and the
     * track (if any) was added.
     */
    fun createPlaylistWithTrack(
        context: Context,
        name: String,
        trackId: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (name.isBlank()) {
            onDone(false)
            return
        }
        val app = context.applicationContext
        scope.launch {
            if (!SpotifyTokenProvider.ensureToken(app)) {
                onDone(false)
                return@launch
            }
            val playlist = Spotify.createPlaylist(name).getOrNull()
            if (playlist == null || playlist.id.isBlank()) {
                Log.w(TAG, "createPlaylist '$name' failed")
                onDone(false)
                return@launch
            }
            val ok = trackId.isBlank() ||
                Spotify.addTracksToPlaylist(playlist.id, listOf("spotify:track:$trackId")).isSuccess
            if (ok && trackId.isNotBlank()) {
                membershipCache[playlist.id] = mutableSetOf(trackId)
                Api.HomeCache.invalidatePlaylist(app, playlist.id)
            }
            onDone(ok)
        }
    }

    /**
     * Returns the track ids contained in [playlistId]. The first call fetches up
     * to 100 entries from Spotify and caches the result. Without a token the
     * result is empty and nothing is cached.
     */
    suspend fun playlistTrackIds(context: Context, playlistId: String): Set<String> {
        membershipCache[playlistId]?.let { return it }
        if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return emptySet()
        val ids = Spotify.playlistTracks(playlistId, limit = 100).getOrNull()
            ?.items.orEmpty()
            .mapNotNull { it.track?.id?.ifBlank { null } }
            .toMutableSet()
        val set = ConcurrentHashMap.newKeySet<String>().apply { addAll(ids) }
        membershipCache[playlistId] = set
        return set
    }
}
