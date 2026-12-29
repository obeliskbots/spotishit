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
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.navigation.albumRoute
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

    /** The album shown, as the list its songs play from; null before it is known. */
    private var list: PhoneList? = null

    /** Names the album as the list that plays, so that Now Playing leads back to it from any of its songs. */
    private fun named(songs: List<SongsModel>) {
        if (songs.isNotEmpty()) list?.let(currentSongState::nameStartedList)
    }

    fun updateQueue(songs: List<SongsModel>) = currentSongState.replaceQueueByUser(songs).also { named(songs) }

    /** Keeps the queue when it plays from [songs] already; see [CurrentSongState.continueList]. */
    fun continueList(songs: List<SongsModel>) = currentSongState.continueList(songs).also { named(songs) }

    fun startShuffled(songs: List<SongsModel>) = currentSongState.startShuffled(songs).also { named(songs) }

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
    private var songsJob: Job? = null

    /** Loads the album that was asked for last again; null before the first one. */
    private var loadAgain: (() -> Unit)? = null

    /**
     * Loads the tracks of the release [id], or, without an id, of the album a catalog search finds.
     * An album opened before in this session is shown at once from
     * [com.music.spotui.data.api.AlbumPageCache].
     */
    fun loadAlbumSongs(name: String, artist: String = "", id: String = "") {
        val key = "$name|$artist|$id"
        if (albumKey == key) return
        albumKey = key
        songsJob?.cancel()
        list = PhoneList(name, albumRoute(name, artist, id = id))
        loadAgain = { loadAlbumSongs(name, artist, id) }
        _details.value = null
        com.music.spotui.data.api.AlbumPageCache.get(name, artist, id)?.let { page ->
            _details.value = page.details
            _songs.value = Response.Success(page.songs)
            return
        }
        _songs.value = Response.Loading()
        songsJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideAlbumPage(name, artist, id).collect { response ->
                if (albumKey != key) return@collect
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
        albumKey = null
        loadAgain?.invoke()
    }

    init {
        fetchAlbums()
    }

    private fun fetchAlbums(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideAlbums().collect { _albums.value = it }
    }
}
