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
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The Liked Songs screen state: the saved tracks plus queue helpers. Playback
 * from this screen is reported under the Liked Songs Spotify context.
 *
 * [notifySavedState] lets other callers mirror a saved/unsaved track into the
 * displayed list without a refetch: the newest instance is updated when one
 * exists.
 */
@HiltViewModel
class LikedSongsViewModel @Inject constructor(
    private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    private var refreshJob: Job? = null

    companion object {
        @Volatile
        private var activeInstance: LikedSongsViewModel? = null

        /**
         * Mirrors a saved or unsaved track into the displayed Liked Songs list.
         * The most recent instance is updated; with no instance there is nothing
         * to update.
         */
        @JvmStatic
        fun notifySavedState(song: SongsModel, saved: Boolean) {
            val instance = activeInstance ?: return
            if (saved) {
                instance.addLocally(song)
            } else {
                instance.removeLocally(song.id)
            }
        }

        /**
         * Reloads the displayed list when a like change was undone. The sync layer
         * calls this after a rejected change, so the list again matches the library.
         * With no instance on screen nothing is reloaded.
         */
        @JvmStatic
        fun refreshIfActive() {
            activeInstance?.refresh()
        }
    }

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState

    val currentSongId: State<Int> get() = currentSongState.songId

    /**
     * After a sign-in, sign-out or switch, the rows of the previous account are dropped and the
     * list is loaded again for the account signed in now (M42).
     */
    private val accountRetired = Runnable {
        viewModelScope.launch(Dispatchers.Main) {
            refreshJob?.cancel()
            _songs.value = Response.Loading()
            refresh()
        }
    }

    init {
        activeInstance = this
        Api.HomeCache.addRetireListener(accountRetired)
        prepareLikedSongs()
    }

    override fun onCleared() {
        Api.HomeCache.removeRetireListener(accountRetired)
        if (activeInstance === this) activeInstance = null
        super.onCleared()
    }

    /** Seeds the screen state from the in-memory or on-disk feed snapshot before the first frame. */
    fun prepareLikedSongs() {
        if (_songs.value is Response.Success) return
        val cached = repository.getCachedLikedSongs()
        if (cached != null) {
            _songs.value = Response.Success(cached)
        }
    }

    fun refresh() {
        prepareLikedSongs()
        refreshJob?.cancel()
        // Answers emitted after an account change belong to the previous account; the check and
        // the assignment run together on the main thread, where the reset runs.
        val generation = Api.HomeCache.generation()
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideLikedSongs().collect {
                withContext(Dispatchers.Main.immediate) { if (Api.HomeCache.generation() == generation) _songs.value = it }
            }
        }
    }

    /** Drops an unliked song from the displayed list without a refetch. */
    fun removeLocally(songId: Int) {
        val current = _songs.value
        if (current is Response.Success) {
            _songs.value = Response.Success(current.data.filterNot { it.id == songId })
        }
    }

    fun updateQueue(songs: List<SongsModel>) {
        currentSongState.replaceQueueByUser(songs, SpotifyPlaybackContext.likedSongs())
    }

    /** Adds rows loaded after playback started from Liked Songs; see [CurrentSongState.followLoadedList]. */
    fun followLoadedRows(songs: List<SongsModel>): Boolean =
        currentSongState.followLoadedList(songs, SpotifyPlaybackContext.likedSongs())

    fun startOrdered(songs: List<SongsModel>): SongsModel? =
        currentSongState.startOrdered(songs, SpotifyPlaybackContext.likedSongs())

    fun startShuffled(songs: List<SongsModel>): SongsModel? =
        currentSongState.startShuffled(songs, SpotifyPlaybackContext.likedSongs())

    /** Pause/resume global playback (the header play button stays visible while playing). */
    fun setPlaying(playing: Boolean) {
        if (playing) SongPlayer.play() else SongPlayer.pause()
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    private fun addLocally(song: SongsModel) {
        val current = _songs.value
        if (current !is Response.Success) return
        if (current.data.any { it.id == song.id }) return
        _songs.value = Response.Success(listOf(song) + current.data)
    }
}
