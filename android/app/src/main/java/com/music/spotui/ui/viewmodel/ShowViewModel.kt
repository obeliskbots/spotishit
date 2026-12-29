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

import android.content.Context
import androidx.compose.runtime.State
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The podcast show screen state: the show's details and follow state, and its episodes, read one
 * page at a time as the list is scrolled. Loading a different show starts over.
 */
@HiltViewModel
class ShowViewModel @Inject constructor(
    @Suppress("unused") private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _show = MutableStateFlow<ShowInfo?>(null)
    val show: StateFlow<ShowInfo?> = _show

    private val _episodes = MutableStateFlow<List<EpisodeInfo>>(emptyList())
    val episodes: StateFlow<List<EpisodeInfo>> = _episodes

    private val _loading = MutableStateFlow(true)

    /** True while the first page or a further page of episodes is being read. */
    val loading: StateFlow<Boolean> = _loading

    private val _error = MutableStateFlow(false)

    /** True when the show or its first page could not be read. */
    val error: StateFlow<Boolean> = _error

    private val _moreFailed = MutableStateFlow(false)

    /** True when the page after the listed episodes could not be read; [loadMore] asks for it again. */
    val moreFailed: StateFlow<Boolean> = _moreFailed

    private val _following = MutableStateFlow(false)
    val following: StateFlow<Boolean> = _following

    private var showKey: String? = null
    private var nextOffset: Int? = 0
    private var pageJob: Job? = null

    fun updateQueue(songs: List<SongsModel>) = currentSongState.replaceQueueByUser(songs)

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    /** Loads [showId] unless it is already shown. */
    fun loadShow(context: Context, showId: String) {
        if (showKey == showId) return
        showKey = showId
        nextOffset = 0
        pageJob?.cancel()
        _show.value = null
        _episodes.value = emptyList()
        _error.value = false
        _moreFailed.value = false
        _loading.value = true
        val app = context.applicationContext
        Podcasts.loadStored(app)
        _following.value = Podcasts.followed.value?.any { it.id == showId } == true
        viewModelScope.launch {
            Podcasts.show(app, showId)
                .onSuccess {
                    if (showKey != showId) return@launch
                    _show.value = it
                    _following.value = it.followed
                }
                .onFailure { if (showKey == showId && _episodes.value.isEmpty()) _error.value = true }
        }
        loadMore(app)
    }

    /** Reads the next page of episodes when there is one and none is being read. */
    fun loadMore(context: Context) {
        val id = showKey ?: return
        val offset = nextOffset ?: return
        if (pageJob?.isActive == true) return
        _loading.value = true
        _moreFailed.value = false
        pageJob = viewModelScope.launch {
            Podcasts.episodes(context.applicationContext, _show.value, id, offset)
                .onSuccess { (items, next) ->
                    // An episode already listed, on an earlier page or earlier on this one, is
                    // left out: the episode list keys its rows by id.
                    val known = _episodes.value.mapTo(HashSet()) { it.id }
                    _episodes.value = _episodes.value + items.filter { known.add(it.id) }
                    nextOffset = next
                    _error.value = false
                }
                .onFailure { if (offset == 0) _error.value = true else _moreFailed.value = true }
            _loading.value = false
        }
    }

    /** Reads the show again after an error. */
    fun retry(context: Context) {
        val id = showKey ?: return
        showKey = null
        loadShow(context, id)
    }

    private var followRequests = 0

    /** Follows or unfollows the show on the listener's account. */
    fun toggleFollow(context: Context, onResult: (Boolean, Boolean) -> Unit) {
        val show = _show.value ?: return
        val follow = !_following.value
        val request = ++followRequests
        _following.value = follow
        viewModelScope.launch {
            val ok = Podcasts.setFollowed(context.applicationContext, show.copy(followed = follow), follow)
            if (request != followRequests) return@launch
            if (!ok) _following.value = !follow
            onResult(follow, ok)
        }
    }
}
