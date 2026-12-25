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
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.LibraryShortcuts
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SnapshotEdits
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.library.FollowedArtists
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
 * Holds the "Your Library" entries, the signed-in account and the followed
 * artists. Entries are seeded from the Home feed cache so the screen renders
 * before the network answer arrives; the navigation layer calls
 * [refreshIfStale] when it becomes visible again.
 */
@HiltViewModel
class LibraryViewModel @Inject constructor(private val repository: AppRepository) : ViewModel() {

    private val _entries: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(
        HomeCache.library?.let { Response.Success(it) }
            ?: Response.Success(LibraryShortcuts.entries()),
    )
    val entries: StateFlow<Response<List<LibraryEntry>>> = _entries

    private val _account: MutableStateFlow<Response<AccountModel>> = MutableStateFlow(Response.Loading())
    val account: StateFlow<Response<AccountModel>> = _account

    /**
     * The account session ([HomeCache.Scope]) that [account] was loaded for, or null before
     * anything was loaded. Set together with [account] on the main thread and reset with it, so a
     * destructive action taken on the shown account (TV Log out) can carry the session it was
     * chosen for and be abandoned when another session was installed since (H37).
     */
    private val _accountScope: MutableStateFlow<HomeCache.Scope?> = MutableStateFlow(null)
    internal val accountScope: StateFlow<HomeCache.Scope?> = _accountScope

    private val _followedArtists: MutableStateFlow<List<ArtistsModel>> = MutableStateFlow(emptyList())
    val followedArtists: StateFlow<List<ArtistsModel>> = _followedArtists

    /** The followed artists as the account last gave them; [followedArtists] shows those still followed. */
    private var loadedArtists: List<ArtistsModel> = emptyList()

    private var libraryRefresh: Job? = null
    private var accountRefresh: Job? = null
    private var followedArtistsRefresh: Job? = null
    private var lastRefreshStartedAt: Long = 0L

    /**
     * The account data generation the shown library rows and followed artists were loaded
     * under, and the account key of the rows. The widgets receive the rows only while both
     * generations still match the current one and the account is signed in (see
     * [updateWidgets]), so rows of a previous account are never stored for them.
     */
    @Volatile private var entriesGeneration = -1L
    @Volatile private var entriesKey = ""
    @Volatile private var artistsGeneration = -1L

    // Changes made from the Library's item menu. Spotify can answer with the previous library for a
    // short while after a change, so these are applied to every answer for the rest of the session,
    // or until the playlist or album is added again. Declared before init, which starts the first load.
    private val removedEntries: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val renamedEntries = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Pictures of playlists changed in this session, by playlist id, shown over the loaded rows. */
    private val recoveredEntries = java.util.concurrent.ConcurrentHashMap<String, String>()

    companion object {
        @Deprecated("Unused; kept for the shipped binary's public surface")
        const val REFRESH_INTERVAL_MS: Long = 30_000L
    }

    /**
     * Drops the rows, the followed artists, the account and the local changes of the account
     * that was signed in, shows the shortcuts that hold no account data, and loads again for the
     * account signed in now. Registered for every account change (sign-in, sign-out, switch).
     */
    private val accountRetired = Runnable {
        viewModelScope.launch(Dispatchers.Main) { forgetAccount() }
    }

    init {
        HomeCache.addRetireListener(accountRetired)
        refresh(force = false)
        // What was added or removed on another page shows here at once.
        viewModelScope.launch {
            SnapshotEdits.libraryEdits.collect { added ->
                if (added != null) removedEntries -= added
                showHeldLibrary()
            }
        }
        // Playlists renamed from the playlist page show their new name here at once.
        viewModelScope.launch {
            com.music.spotui.playlistedit.PlaylistEdit.renames.collect { (id, name) -> renameEntryLocally(id, name) }
        }
        viewModelScope.launch { FollowedArtists.states.collect { showFollowedArtists() } }
        viewModelScope.launch {
            // An artist followed or unfollowed anywhere in the app: the list is read again.
            FollowedArtists.changes.collect {
                followedArtistsRefresh?.cancel()
                followedArtistsRefresh = loadFollowedArtists(force = false)
            }
        }
        viewModelScope.launch {
            // A playlist picture uploaded or changed with its songs shows on its Library row at once.
            com.music.spotui.playlistedit.PlaylistEdit.coverChanges.collect { (id, cover) ->
                recoveredEntries[id] = cover
                _entries.value = overlay(_entries.value)
            }
        }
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

    private fun forgetAccount() {
        libraryRefresh?.cancel()
        accountRefresh?.cancel()
        followedArtistsRefresh?.cancel()
        entriesGeneration = -1L
        entriesKey = ""
        artistsGeneration = -1L
        removedEntries.clear()
        loadedArtists = emptyList()
        renamedEntries.clear()
        recoveredEntries.clear()
        _entries.value = Response.Success(LibraryShortcuts.entries())
        _followedArtists.value = emptyList()
        _account.value = Response.Loading()
        _accountScope.value = null
        refresh(force = false)
    }

    override fun onCleared() {
        HomeCache.removeRetireListener(accountRetired)
        super.onCleared()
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
        val app = repository.appContext
        val scope = HomeCache.scope(app)
        val generation = scope.generation
        repository.provideLibrary(force).collect { response ->
            val shown = overlay(response)
            // An answer that arrives after the account changed belongs to the previous account.
            // The check, the rows and their account tags are set together on the main thread,
            // where the reset after an account change runs, so rows that passed the check are
            // never shown or handed to the widgets after that reset (M42).
            withContext(Dispatchers.Main.immediate) {
                if (!HomeCache.isCurrent(app, scope.key, generation)) return@withContext
                _entries.value = shown
                if (response is Response.Success) {
                    entriesKey = scope.key
                    entriesGeneration = generation
                    updateWidgets()
                }
            }
        }
    }

    private fun loadFollowedArtists(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        val app = repository.appContext
        val scope = HomeCache.scope(app)
        val generation = scope.generation
        repository.provideFollowedArtists(force).collect { artists ->
            withContext(Dispatchers.Main.immediate) {
                if (!HomeCache.isCurrent(app, scope.key, generation)) return@withContext
                loadedArtists = artists
                FollowedArtists.listed(app, artists.map { it.id })
                showFollowedArtists()
                artistsGeneration = generation
                updateWidgets()
            }
        }
    }

    private fun overlay(response: Response<List<LibraryEntry>>): Response<List<LibraryEntry>> {
        if (response !is Response.Success) return response
        if (removedEntries.isEmpty() && renamedEntries.isEmpty() && recoveredEntries.isEmpty()) return response
        return Response.Success(
            response.data.orEmpty()
                .filterNot { it.spotifyId in removedEntries }
                .map { entry -> renamedEntries[entry.spotifyId]?.let { entry.copy(name = it) } ?: entry }
                .map { entry ->
                    val cover = recoveredEntries[entry.spotifyId]
                    if (cover != null && entry.isPlaylist) entry.copy(coverUri = cover) else entry
                },
        )
    }

    /** The songs of playlist [id] held in memory or in the offline catalog; empty when none are. */
    suspend fun heldPlaylistSongs(id: String): List<com.music.spotui.data.entity.SongsModel> =
        withContext(Dispatchers.IO) { repository.memoryPlaylistSongs(id) ?: repository.getCachedPlaylistSongs(id) }

    /** The same, joined with the songs the listener added on this phone. */
    suspend fun heldJoinedPlaylistSongs(id: String): List<com.music.spotui.data.entity.SongsModel> =
        withContext(Dispatchers.IO) { repository.joinAdditions(id, heldPlaylistSongs(id)) }

    /**
     * The songs of playlist [id] for an action started from the Library (download, add to the
     * queue or to another playlist): the playlist is read as its page reads it, which answers from
     * the held list while that is recent, and the last list it gives is returned. Null when the
     * songs could not be read and none are held.
     */
    suspend fun playlistSongs(id: String): List<com.music.spotui.data.entity.SongsModel>? = withContext(Dispatchers.IO) {
        var last: List<com.music.spotui.data.entity.SongsModel>? = null
        repository.provideJoinedPlaylistSongs(id).collect { response ->
            if (response is Response.Success) last = response.data
        }
        last ?: heldJoinedPlaylistSongs(id).ifEmpty { null }
    }

    /** Hides a removed playlist or album at once, before the library answers again. */
    fun removeEntryLocally(spotifyId: String) {
        removedEntries += spotifyId
        _entries.value = overlay(_entries.value)
        updateWidgets()
    }

    /** Shows a playlist or album again whose removal the account did not take. */
    fun restoreEntryLocally(spotifyId: String) {
        removedEntries -= spotifyId
        // Without a connection the rows come from the stored copy and none are held.
        if (!showHeldLibrary()) refresh(force = false)
    }

    /**
     * Shows the library list held in memory, which changes made in the app are applied to. Before
     * the first answer for the account signed in now there is nothing to replace. Returns whether
     * a list was shown.
     */
    private fun showHeldLibrary(): Boolean {
        if (entriesGeneration != HomeCache.generation()) return false
        val held = HomeCache.library ?: return false
        _entries.value = overlay(Response.Success(held))
        updateWidgets()
        return true
    }

    /** Shows the loaded artists without those the listener stopped following since. */
    private fun showFollowedArtists() {
        val states = FollowedArtists.states.value
        val shown = loadedArtists.filterNot { states[it.id] == false }
        if (shown == _followedArtists.value) return
        _followedArtists.value = shown
        updateWidgets()
    }

    /** Shows a renamed playlist under its new name at once. */
    fun renameEntryLocally(spotifyId: String, name: String) {
        renamedEntries[spotifyId] = name
        _entries.value = overlay(_entries.value)
    }

    /**
     * Hands the current Library rows to the home screen widgets, tagged with the account they were
     * loaded for. Called on the main thread, where the rows and their tags change together, so
     * the tags always describe these rows. Shortcuts are stored, not drawn here.
     */
    private fun updateWidgets() {
        val generation = entriesGeneration
        if (generation < 0) return
        val entries = (_entries.value as? Response.Success)?.data.orEmpty()
        // Followed artists loaded under another generation belong to another account (or are
        // not loaded yet for this one) and are left out until they reload.
        val artists = if (artistsGeneration == generation) _followedArtists.value else emptyList()
        com.music.spotui.ui.widget.WidgetFeed.libraryLoaded(repository.appContext, entries, artists, entriesKey, generation)
    }

    private fun loadAccount(force: Boolean): Job = viewModelScope.launch(Dispatchers.IO) {
        val app = repository.appContext
        val scope = HomeCache.scope(app)
        repository.provideAccount(force).collect {
            withContext(Dispatchers.Main.immediate) {
                if (HomeCache.isCurrent(app, scope.key, scope.generation)) {
                    _account.value = it
                    _accountScope.value = scope
                }
            }
        }
    }
}
