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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.NavigationContentPrefetcher
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Holds the Home feeds: the main sections, the followed artists and the new
 * releases. Each feed is seeded from the Home feed cache when one exists so
 * the screen renders without waiting for the network, and the navigation
 * layer calls [refreshIfStale] when it becomes visible again.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: AppRepository,
    private val navigationPrefetcher: NavigationContentPrefetcher,
) : ViewModel() {

    private val _albums: MutableStateFlow<Response<List<AlbumsModel>>> = MutableStateFlow(
        Api.HomeCache.albums?.let { Response.Success(it) } ?: Response.Loading(),
    )
    val albums: StateFlow<Response<List<AlbumsModel>>> = _albums

    private val _artists: MutableStateFlow<Response<List<ArtistsModel>>> = MutableStateFlow(
        Api.HomeCache.artists?.let { Response.Success(it) } ?: Response.Loading(),
    )
    val artists: StateFlow<Response<List<ArtistsModel>>> = _artists

    private val _home: MutableStateFlow<Response<HomeFeedModel>> = MutableStateFlow(
        Api.HomeCache.home?.let { Response.Success(it) } ?: Response.Loading(),
    )
    val home: StateFlow<Response<HomeFeedModel>> = _home

    private var homeRefresh: Job? = null
    private var artistRefresh: Job? = null
    private var albumRefresh: Job? = null
    private var likedWarmJob: Job? = null
    private var lastRefreshStartedAt: Long = 0L

    /**
     * Prewarms the top cached Liked Songs in the background shortly after Home opens so opening
     * Liked Songs or tapping a saved track hits an already-verified extension intro cache.
     */
    fun warmLikedSongs(context: Context) {
        if (likedWarmJob != null) return
        val appContext = context.applicationContext
        likedWarmJob = viewModelScope.launch(Dispatchers.IO) {
            delay(1_200L)
            val cached = runCatching { repository.getCachedLikedSongs() }.getOrNull().orEmpty()
            if (cached.isNotEmpty()) {
                SongPlayer.prefetchSongs(cached, appContext, count = 12)
            }
        }
    }

    companion object {
        @Deprecated("Unused; kept for the shipped binary's public surface")
        const val REFRESH_INTERVAL_MS: Long = 30_000L
    }

    init {
        refresh()
    }

    /**
     * Cancels any in-flight loads and starts fresh ones for the home feed, the
     * artists and the albums.
     */
    fun refresh() {
        lastRefreshStartedAt = System.currentTimeMillis()
        homeRefresh?.cancel()
        artistRefresh?.cancel()
        albumRefresh?.cancel()
        homeRefresh = fetchHome()
        artistRefresh = fetchArtists()
        albumRefresh = fetchAlbums()
    }

    /** Refreshes when the last home answer was an error or older than five minutes. */
    fun refreshIfStale() {
        if (_home.value is Response.Error ||
            System.currentTimeMillis() - lastRefreshStartedAt >= 300_000L
        ) {
            refresh()
        }
    }

    private fun fetchHome(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideHomeFeed().collect { _home.value = it }
    }

    private fun fetchArtists(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideArtists().collect { _artists.value = it }
    }

    private fun fetchAlbums(): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideAlbums().collect { _albums.value = it }
    }
}
