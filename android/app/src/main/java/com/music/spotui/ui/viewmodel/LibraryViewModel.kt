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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.widget.WidgetState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Holds the "Your Library" entries, the signed-in account and the followed
 * artists. Entries are seeded from the Home feed cache so the screen renders
 * before the network answer arrives; the navigation layer calls
 * [refreshIfStale] when it becomes visible again.
 */
@HiltViewModel
class LibraryViewModel @Inject constructor(private val repository: AppRepository) : ViewModel() {

    private val _entries: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(
        Api.HomeCache.library?.let { Response.Success(it) }
            ?: Response.Success(Api.HomeCache.defaultLibraryEntries()),
    )
    val entries: StateFlow<Response<List<LibraryEntry>>> = _entries

    private val _account: MutableStateFlow<Response<AccountModel>> = MutableStateFlow(Response.Loading())
    val account: StateFlow<Response<AccountModel>> = _account

    private val _followedArtists: MutableStateFlow<List<ArtistsModel>> = MutableStateFlow(emptyList())
    val followedArtists: StateFlow<List<ArtistsModel>> = _followedArtists

    private var libraryRefresh: Job? = null
    private var accountRefresh: Job? = null
    private var followedArtistsRefresh: Job? = null
    private var lastRefreshStartedAt: Long = 0L

    // Changes made from the Library's item menu. Spotify can answer with the previous library for a
    // short while after a change, so these are applied to every answer for the rest of the session.
    // Declared before init, which starts the first load.
    private val removedEntries: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val removedArtists: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val renamedEntries = java.util.concurrent.ConcurrentHashMap<String, String>()

    companion object {
        @Deprecated("Unused; kept for the shipped binary's public surface")
        const val REFRESH_INTERVAL_MS: Long = 30_000L
    }

    init {
        refresh(force = false)
    }

    /**
     * Cancels any in-flight loads and starts fresh ones for the entries, the
     * account and the followed artists.
     */
    fun refresh() = refresh(force = true)

    private fun refresh(force: Boolean) {
        lastRefreshStartedAt = System.currentTimeMillis()
        libraryRefresh?.cancel()
        accountRefresh?.cancel()
        followedArtistsRefresh?.cancel()
        libraryRefresh = load(force)
        accountRefresh = loadAccount(force)
        followedArtistsRefresh = loadFollowedArtists(force)
    }

    /** Refreshes when the last answer was an error or older than 30 seconds. */
    fun refreshIfStale() {
        if (_entries.value is Response.Error ||
            System.currentTimeMillis() - lastRefreshStartedAt >= REFRESH_INTERVAL_MS
        ) {
            refresh(force = false)
        }
    }

    fun load(force: Boolean = false): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideLibrary(force).collect { response ->
            _entries.value = overlay(response)
            if (response is Response.Success) updateWidgets()
        }
    }

    private fun loadFollowedArtists(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideFollowedArtists(force).collect { artists ->
            _followedArtists.value = artists.filterNot { it.id.isNotBlank() && it.id in removedArtists }
            updateWidgets()
        }
    }

    private fun overlay(response: Response<List<LibraryEntry>>): Response<List<LibraryEntry>> {
        if (response !is Response.Success) return response
        if (removedEntries.isEmpty() && renamedEntries.isEmpty()) return response
        return Response.Success(
            response.data.orEmpty()
                .filterNot { it.spotifyId in removedEntries }
                .map { entry -> renamedEntries[entry.spotifyId]?.let { entry.copy(name = it) } ?: entry },
        )
    }

    /** Hides a removed playlist or album at once, before the library answers again. */
    fun removeEntryLocally(spotifyId: String) {
        removedEntries += spotifyId
        _entries.value = overlay(_entries.value)
        updateWidgets()
    }

    /** Hides an unfollowed artist at once. */
    fun removeArtistLocally(artistId: String) {
        removedArtists += artistId
        _followedArtists.value = _followedArtists.value.filterNot { it.id == artistId }
        updateWidgets()
    }

    /** Shows a renamed playlist under its new name at once. */
    fun renameEntryLocally(spotifyId: String, name: String) {
        renamedEntries[spotifyId] = name
        _entries.value = overlay(_entries.value)
    }

    /** Hands the current Library rows to the home screen widgets. Shortcuts are stored, not drawn here. */
    private fun updateWidgets() {
        val entries = (_entries.value as? Response.Success)?.data.orEmpty()
        WidgetState.saveLibrary(MyApplication.instance, entries, _followedArtists.value)
    }

    private fun loadAccount(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        repository.provideAccount(force).collect { _account.value = it }
    }
}
