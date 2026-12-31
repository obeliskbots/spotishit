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

package com.music.spotui.ui.viewmodel

import androidx.compose.runtime.State
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.PlaylistSortField
import com.music.spotui.ui.screens.PlaylistSortStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The playlist screen state: the playlist header and its tracks. Opening a
 * playlist seeds both from the stored feed snapshot when one exists, then the
 * network refresh replaces them. Playback from this screen is reported under
 * the playlist's Spotify context.
 */
@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    private val _playlist: MutableStateFlow<Response<AlbumsModel>> = MutableStateFlow(Response.Loading())
    val playlist: StateFlow<Response<AlbumsModel>> = _playlist

    private val _readingSongs = MutableStateFlow(false)

    /** True while the songs of the open playlist are being read, so more of them may still come. */
    val readingSongs: StateFlow<Boolean> = _readingSongs

    private val _rowsArriving = MutableStateFlow(false)

    /**
     * True while the page of a playlist that was not stored fills up: the rows shown are the first
     * ones only. A stored list is whole, also while it is compared with the playlist service.
     */
    val rowsArriving: StateFlow<Boolean> = _rowsArriving

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    private var playlistKey: String? = null
    private var playlistRefreshJob: Job? = null
    private var songsRefreshJob: Job? = null
    private var snapshotJob: Job? = null
    /** The account data generation the shown rows were seeded under (see [preparePlaylist]). */
    private var seededGeneration = -1L

    /**
     * After a sign-in, sign-out or switch, the rows and header of the previous account are
     * dropped and the open playlist is loaded again for the account signed in now.
     */
    private val accountRetired = Runnable {
        viewModelScope.launch(Dispatchers.Main) {
            val key = playlistKey ?: return@launch
            _songs.value = Response.Loading()
            _playlist.value = Response.Loading()
            seededGeneration = -1L
            recentEdits.clear()
            loadPlaylist(key)
        }
    }

    init {
        HomeCache.addRetireListener(accountRetired)
    }

    override fun onCleared() {
        HomeCache.removeRetireListener(accountRetired)
        super.onCleared()
    }

    /** Replaces the queue with [songs] minus rows that carry no metadata. Unavailable rows stay queued and are passed over during playback. */
    fun updateQueue(songs: List<SongsModel>) =
        currentSongState.replaceQueueByUser(PlaybackTransitionGuard.withoutBlankRows(songs), SpotifyPlaybackContext.playlist(playlistKey ?: ""))

    /** Keeps the queue when it plays from [songs] already; see [CurrentSongState.continueList]. */
    fun continueList(songs: List<SongsModel>) =
        currentSongState.continueList(PlaybackTransitionGuard.withoutBlankRows(songs), SpotifyPlaybackContext.playlist(playlistKey ?: ""))

    /** Adds rows loaded after playback started from this playlist; see [CurrentSongState.followLoadedList]. */
    fun followLoadedRows(songs: List<SongsModel>) = currentSongState.followLoadedList(PlaybackTransitionGuard.withoutBlankRows(songs))

    /** Makes [picked], one of the [songs] recommended under the playlist, the current song and lets the others follow. */
    fun playRecommended(picked: SongsModel, songs: List<SongsModel>) {
        currentSongState.replaceQueueByUser(songs)
        updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, songs.indexOf(picked), picked.album)
    }

    fun startOrdered(songs: List<SongsModel>): SongsModel? =
        currentSongState.startOrdered(songs, SpotifyPlaybackContext.playlist(playlistKey ?: ""))

    fun startShuffled(songs: List<SongsModel>): SongsModel? =
        currentSongState.startShuffled(songs, SpotifyPlaybackContext.playlist(playlistKey ?: ""))

    /** Pause/resume global playback (the header play button stays visible while playing). */
    fun setPlaying(playing: Boolean) {
        if (playing) SongPlayer.play() else SongPlayer.pause()
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    val likeState = currentSongState.likeState

    fun updateLikeState(likeState: Boolean) {
        currentSongState.updateLikeState(likeState)
    }

    /**
     * Seeds the header and the tracks from the stored feed snapshot when a new
     * playlist is opened, so the screen renders without waiting for the
     * network. The previous refresh jobs are cancelled either way.
     *
     * This runs on the main thread (it is called while the screen is composed), so only the
     * in-memory copies are read here. A copy that is only in the offline catalog on disk is
     * read on an I/O thread and shown if the same playlist is still open and nothing newer
     * has been shown in the meantime.
     *
     * The rows are tied to the account data generation they were read under: after a sign-in,
     * sign-out or language change the same playlist is seeded again, and a disk copy read
     * across such a change is not shown.
     */
    fun preparePlaylist(playlistId: String) {
        val generation = HomeCache.generation()
        if (playlistKey == playlistId && _songs.value is Response.Success && seededGeneration == generation) return
        playlistRefreshJob?.cancel()
        songsRefreshJob?.cancel()
        snapshotJob?.cancel()
        playlistKey = playlistId
        seededGeneration = generation
        val cachedHeader = repository.memoryPlaylist(playlistId)
        val cachedSongs = repository.memoryPlaylistSongs(playlistId)
        _playlist.value = cachedHeader?.let { Response.Success(it) } ?: Response.Loading()
        _songs.value = if (cachedSongs != null && (cachedSongs.isNotEmpty() || cachedHeader != null)) {
            Response.Success(cachedSongs)
        } else {
            Response.Loading()
        }
        if (cachedHeader != null && cachedSongs != null) return
        snapshotJob = viewModelScope.launch(Dispatchers.IO) {
            val header = cachedHeader ?: repository.getCachedPlaylist(playlistId)
            val songs = cachedSongs ?: repository.getCachedPlaylistSongs(playlistId)
            withContext(Dispatchers.Main) {
                if (playlistKey != playlistId || HomeCache.generation() != generation) return@withContext
                if (header != null && _playlist.value !is Response.Success) {
                    _playlist.value = Response.Success(header)
                }
                if ((songs.isNotEmpty() || header != null) && _songs.value !is Response.Success) {
                    _songs.value = Response.Success(songs)
                }
            }
        }
    }

    fun loadPlaylist(playlistId: String) {
        playlistKey = playlistId
        playlistRefreshJob?.cancel()
        songsRefreshJob?.cancel()
        // Answers emitted after a sign-in, sign-out or switch belong to the previous account. The
        // check and the assignment run together on the main thread, where the reset after an
        // account change runs, so an answer that passed the check is never shown after it (M42).
        val generation = HomeCache.generation()
        playlistRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            // The playlist's own order is the only one that later rows do not change.
            val ownOrder = PlaylistSortStore.load(repository.appContext, playlistId).field == PlaylistSortField.CUSTOM
            val showFirst: suspend (List<SongsModel>) -> Unit = { rows ->
                withContext(Dispatchers.Main.immediate) {
                    if (ownOrder && HomeCache.generation() == generation && _songs.value is Response.Loading) {
                        _songs.value = withRecentEdits(playlistId, Response.Success(rows))
                    }
                }
            }
            repository.providePlaylist(playlistId, showFirst).collect {
                withContext(Dispatchers.Main.immediate) { if (HomeCache.generation() == generation) _playlist.value = it }
            }
        }
        _readingSongs.value = true
        _rowsArriving.value = false
        songsRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            repository.providePlaylistSongs(playlistId).collect {
                withContext(Dispatchers.Main.immediate) {
                    if (it is Response.Loading) _rowsArriving.value = true
                    if (HomeCache.generation() == generation) _songs.value = withRecentEdits(playlistId, it)
                }
            }
            _rowsArriving.value = false
            _readingSongs.value = false
        }
    }

    /** A change made in the app to the songs of [playlistId], with when it was made. */
    private class LocalEdit(val playlistId: String, val at: Long, val edit: (List<SongsModel>) -> List<SongsModel>)

    private val recentEdits = ArrayList<LocalEdit>()

    /**
     * Shows a change made in the app to the songs of [playlistId] (a new order, songs taken out)
     * at once, before the playlist service confirms it. A list read meanwhile, which can predate
     * the change, gets the same change for [LOCAL_EDIT_WINDOW_MS]; the edits are written so that
     * applying one twice gives the same list. With [reset] the earlier changes to the playlist
     * are no longer applied to lists read later, as when a change is taken back. Runs on the main
     * thread.
     */
    fun applyLocalEdit(playlistId: String, reset: Boolean = false, edit: (List<SongsModel>) -> List<SongsModel>) {
        val now = android.os.SystemClock.elapsedRealtime()
        recentEdits.removeAll { now - it.at > LOCAL_EDIT_WINDOW_MS || (reset && it.playlistId == playlistId) }
        recentEdits += LocalEdit(playlistId, now, edit)
        if (playlistKey != playlistId) return
        val shown = (_songs.value as? Response.Success)?.data ?: return
        _songs.value = Response.Success(edit(shown))
    }

    private fun withRecentEdits(playlistId: String, value: Response<List<SongsModel>>): Response<List<SongsModel>> {
        if (recentEdits.isEmpty() || value !is Response.Success) return value
        val now = android.os.SystemClock.elapsedRealtime()
        recentEdits.removeAll { now - it.at > LOCAL_EDIT_WINDOW_MS }
        var rows = value.data
        for (local in recentEdits) if (local.playlistId == playlistId) rows = local.edit(rows)
        return if (rows === value.data) value else Response.Success(rows)
    }

    private companion object {
        /** How long a change made in the app is applied again to lists read after it. */
        const val LOCAL_EDIT_WINDOW_MS = 30_000L
    }
}
