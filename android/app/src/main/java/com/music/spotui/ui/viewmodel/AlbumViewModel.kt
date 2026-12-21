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
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The album browser state: the albums available to open plus the tracks of
 * the album the screen is showing. Loading a different album starts a fresh
 * track collection.
 */
@HiltViewModel
class AlbumViewModel @Inject constructor(
    private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState

    val currentSongId: State<Int> get() = currentSongState.songId

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    private val _details: MutableStateFlow<AlbumDetails?> = MutableStateFlow(null)
    /** The release date, label and copyright lines of the album shown; null until they load. */
    val details: StateFlow<AlbumDetails?> = _details

    private val _albums: MutableStateFlow<Response<List<AlbumsModel>>> = MutableStateFlow(Response.Loading())
    val albums: StateFlow<Response<List<AlbumsModel>>> = _albums

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    fun updateQueue(songs: List<SongsModel>) = currentSongState.replaceQueueByUser(songs)

    fun startShuffled(songs: List<SongsModel>) = currentSongState.startShuffled(songs)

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

    private var albumKey: String? = null

    private var albumArtist: Pair<String, String>? = null

    /**
     * Loads the tracks for a specific album (resolved via Spotify search). An album opened before
     * in this session is shown at once from [com.music.spotui.data.api.AlbumPageCache].
     */
    fun loadAlbumSongs(name: String, artist: String = "") {
        val key = "$name|$artist"
        if (albumKey == key) return
        albumKey = key
        albumArtist = name to artist
        _details.value = null
        com.music.spotui.data.api.AlbumPageCache.get(name, artist)?.let { page ->
            _details.value = page.details
            _songs.value = Response.Success(page.songs)
            return
        }
        _songs.value = Response.Loading()
        viewModelScope.launch(Dispatchers.IO) {
            repository.provideAlbumPage(name, artist).collect { response ->
                _songs.value = when (response) {
                    is Response.Success -> {
                        _details.value = response.data.details
                        Response.Success(response.data.songs)
                    }
                    is Response.Error -> Response.Error(response.error)
                    is Response.Loading -> Response.Loading()
                }
            }
        }
    }

    /** Loads the album shown again after a failed attempt. */
    fun reloadAlbumSongs() {
        val (name, artist) = albumArtist ?: return
        albumKey = null
        loadAlbumSongs(name, artist)
    }

    init {
        fetchAlbums()
    }

    private fun fetchAlbums(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideAlbums().collect { _albums.value = it }
    }
}
