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
import kotlinx.coroutines.withContext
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
            // Liked Songs is not on Home itself. A phone with little memory or few cores warms it
            // only while a song plays, when an extension is already running, so opening Home
            // starts no extension process there.
            if (com.music.spotui.cache.BackgroundBudget.lowEndDevice(appContext) &&
                !SongPlayer.playingOrStarting()
            ) {
                return@launch
            }
            val cached = runCatching { repository.getCachedLikedSongs() }.getOrNull().orEmpty()
            if (cached.isNotEmpty()) {
                // Only the first rows are warmed, so only they are registered.
                SongPlayer.prefetchSongs(cached.take(12), appContext, count = 12)
            }
        }
    }

    companion object {
        @Deprecated("Unused; kept for the shipped binary's public surface")
        const val REFRESH_INTERVAL_MS: Long = 30_000L
    }

    /**
     * After a sign-in, sign-out or switch, the feeds of the previous account are dropped and
     * loaded again for the account signed in now; loads that were running for the previous one
     * keep nothing (see [fetchHome]).
     */
    private val accountRetired = Runnable {
        viewModelScope.launch(Dispatchers.Main) {
            _home.value = Response.Loading()
            _artists.value = Response.Loading()
            _albums.value = Response.Loading()
            load(force = false)
        }
    }

    init {
        Api.HomeCache.addRetireListener(accountRetired)
        // The first load may share the request the start-up warm-up already sent.
        load(force = false)
    }

    override fun onCleared() {
        Api.HomeCache.removeRetireListener(accountRetired)
        super.onCleared()
    }

    /**
     * Cancels any in-flight loads and starts fresh ones for the home feed, the
     * artists and the albums. A result shared from the last few seconds is not
     * reused, because the listener asked for new data.
     */
    fun refresh() {
        load(force = true)
    }

    /** Refreshes when the last home answer was an error or older than five minutes. */
    fun refreshIfStale() {
        if (_home.value is Response.Error ||
            System.currentTimeMillis() - lastRefreshStartedAt >= 300_000L
        ) {
            load(force = false)
        }
    }

    private var fallbackStarted = false

    /** Loads fallback album and artist feeds when the main Home feed is unavailable or empty. */
    fun ensureFallbackLoaded(force: Boolean = false) {
        if (!force && fallbackStarted && _artists.value !is Response.Error && _albums.value !is Response.Error) return
        fallbackStarted = true
        artistRefresh?.cancel()
        albumRefresh?.cancel()
        artistRefresh = fetchArtists(force)
        albumRefresh = fetchAlbums(force)
    }

    /**
     * Loads the new releases for the New releases block on Home, once per Home load. The list is
     * cached per account, so a later open shows it before the network answers.
     */
    fun ensureNewReleases() {
        if (newReleasesStarted && _albums.value !is Response.Error) return
        newReleasesStarted = true
        if (albumRefresh?.isActive == true) return
        albumRefresh = fetchAlbums(false)
    }

    private var newReleasesStarted = false

    private fun load(force: Boolean) {
        lastRefreshStartedAt = System.currentTimeMillis()
        homeRefresh?.cancel()
        artistRefresh?.cancel()
        albumRefresh?.cancel()
        fallbackStarted = false
        newReleasesStarted = false
        homeRefresh = fetchHome(force)
    }

    // Each load keeps only answers given while the account data generation it started under is
    // still current: a value read for the previous account (from memory, the offline catalog or
    // the network) and emitted after a sign-in, sign-out or switch is dropped. The check and the
    // assignment run together on the main thread, where the reset after an account change runs,
    // so a value that passed the check is never assigned after that reset (M42).

    private suspend fun publishIfCurrent(generation: Long, block: () -> Unit) {
        withContext(Dispatchers.Main.immediate) { if (Api.HomeCache.generation() == generation) block() }
    }

    private fun fetchHome(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        val generation = Api.HomeCache.generation()
        repository.provideHomeFeed(force).collect { result ->
            publishIfCurrent(generation) {
                _home.value = result
                val emptySuccess = result is Response.Success && result.data.sections.isEmpty()
                if (result is Response.Error || emptySuccess) {
                    ensureFallbackLoaded(force)
                }
            }
        }
    }

    private fun fetchArtists(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        val generation = Api.HomeCache.generation()
        repository.provideArtists(force).collect { publishIfCurrent(generation) { _artists.value = it } }
    }

    private fun fetchAlbums(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        val generation = Api.HomeCache.generation()
        repository.provideAlbums(force).collect { publishIfCurrent(generation) { _albums.value = it } }
    }
}
