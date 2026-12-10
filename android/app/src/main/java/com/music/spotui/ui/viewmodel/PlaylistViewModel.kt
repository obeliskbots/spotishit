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
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    private var playlistKey: String? = null
    private var playlistRefreshJob: Job? = null
    private var songsRefreshJob: Job? = null

    /** Replaces the queue with [songs] minus rows that carry no metadata. Unavailable rows stay queued and are passed over during playback. */
    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(PlaybackTransitionGuard.withoutBlankRows(songs))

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
     */
    fun preparePlaylist(playlistId: String) {
        if (playlistKey == playlistId && _songs.value is Response.Success) return
        playlistRefreshJob?.cancel()
        songsRefreshJob?.cancel()
        playlistKey = playlistId
        val cachedHeader = repository.getCachedPlaylist(playlistId)
        val cachedSongs = repository.getCachedPlaylistSongs(playlistId)
        _playlist.value = cachedHeader?.let { Response.Success(it) } ?: Response.Loading()
        _songs.value = if (cachedSongs.isNotEmpty() || cachedHeader != null) {
            Response.Success(cachedSongs)
        } else {
            Response.Loading()
        }
    }

    fun loadPlaylist(playlistId: String) {
        playlistKey = playlistId
        playlistRefreshJob?.cancel()
        songsRefreshJob?.cancel()
        playlistRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            repository.providePlaylist(playlistId).collect { _playlist.value = it }
        }
        songsRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            repository.providePlaylistSongs(playlistId).collect { _songs.value = it }
        }
    }
}
