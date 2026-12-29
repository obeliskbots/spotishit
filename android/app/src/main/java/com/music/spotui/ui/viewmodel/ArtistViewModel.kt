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
import com.music.spotui.data.api.ArtistPageCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The artist screen state: the top artists, the top tracks and the full
 * artist overview. Each of those is loaded only once per artist key, so
 * re-entering the same artist keeps what is already shown.
 */
@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    private val _artists: MutableStateFlow<Response<List<ArtistsModel>>> = MutableStateFlow(Response.Loading())
    val artists: StateFlow<Response<List<ArtistsModel>>> = _artists

    private val _overview: MutableStateFlow<Response<ArtistOverviewModel>> = MutableStateFlow(Response.Loading())
    val overview: StateFlow<Response<ArtistOverviewModel>> = _overview

    /** Plays [songs] of the artist shown, whose page Now Playing then leads to. */
    fun updateQueue(songs: List<SongsModel>) {
        currentSongState.replaceQueueByUser(songs)
        val artist = (_overview.value as? Response.Success)?.data ?: return
        if (songs.isNotEmpty() && artist.name.isNotBlank()) {
            currentSongState.nameStartedList(PhoneList(artist.name, artistRoute(artist.name, artist.id)))
        }
    }

    /** Plays [songs] of the artist shown in shuffled order, whose page Now Playing then leads to. */
    fun startShuffled(songs: List<SongsModel>): SongsModel? {
        val first = currentSongState.startShuffled(songs)
        val artist = (_overview.value as? Response.Success)?.data ?: return first
        if (songs.isNotEmpty() && artist.name.isNotBlank()) {
            currentSongState.nameStartedList(PhoneList(artist.name, artistRoute(artist.name, artist.id)))
        }
        return first
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    val likeState = currentSongState.likeState

    fun updateLikeState(likeState: Boolean) {
        currentSongState.updateLikeState(likeState)
    }

    private var loadedOverview: String? = null
    private var overviewJob: Job? = null

    init {
        fetchArtists()
    }

    // Loads the full Spotify-style artist page (header, monthly listeners, bio,
    // popular tracks, discography, related artists) in one GQL round-trip.
    // Passing the exact Spotify artist id avoids the fuzzy name search.
    fun loadArtistOverview(artistName: String, artistId: String = "") {
        val key = artistId.ifBlank { artistName }
        if (loadedOverview == key) return
        loadedOverview = key
        overviewJob?.cancel()
        // A page opened before in this session stands with the first frame.
        ArtistPageCache.get(artistId)?.let { page ->
            _songs.value = Response.Success(page.topTracks.map { it.song })
            _overview.value = Response.Success(page)
            return
        }
        _overview.value = Response.Loading()
        _songs.value = Response.Loading()
        overviewJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideArtistOverview(artistName, artistId).collect { overview ->
                if (loadedOverview != key) return@collect
                _overview.value = overview
                // Keep the legacy songs flow in sync (popular tracks) so any
                // other consumer and the play/queue helpers still work.
                if (overview is Response.Success) {
                    _songs.value = Response.Success(overview.data.topTracks.map { it.song })
                }
            }
        }
    }

    /** Loads the artist page again after a failed attempt. */
    fun reloadArtistOverview(artistName: String, artistId: String = "") {
        loadedOverview = null
        loadArtistOverview(artistName, artistId)
    }

    private fun fetchArtists(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideArtists().collect { _artists.value = it }
    }
}
