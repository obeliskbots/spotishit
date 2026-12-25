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


package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistPicker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Changes to the lists of the account that the app knows about before it reads them again: a song
 * liked or removed, a new order, a playlist added to the library. Each names the account
 * ([HomeCache.Scope]) that was read before the change was sent. Memory and the stored list change
 * only while that account is still signed in.
 */
internal object SnapshotEdits {
    private val editedLibrary = MutableSharedFlow<String?>(extraBufferCapacity = 16)

    /**
     * Sent after each change [editLibrary] made, with the id of the playlist or album it put
     * into the library, or null for other changes.
     */
    val libraryEdits: SharedFlow<String?> = editedLibrary.asSharedFlow()

    /**
     * Applies [change] to the songs of [playlistId]. A change made in the app (a new order, songs
     * taken out) is shown this way before the playlist service confirms it.
     */
    fun editPlaylist(context: Context, playlistId: String, scope: HomeCache.Scope, change: (List<SongsModel>) -> List<SongsModel>) {
        if (playlistId.isNotBlank()) editSongs(context, StoredTrackList.Playlist(playlistId), scope, change)
    }

    /** Removes the songs [songIds] from Liked Songs, after Spotify confirmed the removal. */
    fun removeLiked(context: Context, scope: HomeCache.Scope, songIds: Set<String>) {
        if (songIds.isEmpty()) return
        editSongs(context, StoredTrackList.LikedSongs, scope) { songs -> songs.filterNot { it.id.toString() in songIds } }
    }

    /**
     * Puts [songs], whose like Spotify confirmed, at the top of Liked Songs. Songs the list holds
     * stay where they are.
     */
    fun addLiked(context: Context, scope: HomeCache.Scope, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        editSongs(context, StoredTrackList.LikedSongs, scope) { withSongsFirst(songs, it) }
    }

    /**
     * Applies [change] to [list], in memory and in the stored copy, each as it is now under the
     * lock that every list write takes, so a list saved meanwhile is never replaced by an older
     * copy (H33). A complete list stays complete and a partial one stays partial; a stored list
     * that cannot be rewritten is marked stale. In every case the stored list is marked for a
     * staleness check, so the next visit compares it with the library.
     */
    private fun editSongs(context: Context, list: StoredTrackList, scope: HomeCache.Scope, change: (List<SongsModel>) -> List<SongsModel>) {
        if (scope.key.isBlank()) return
        val catalog = HomeCache.persistent(context)
        HomeCache.underListLock {
            val current = HomeCache.publish(context, scope.key, scope.generation) {
                val held = list.held ?: return@publish
                val changed = change(held)
                if (changed == held) return@publish
                val complete = HomeCache.isComplete(list.id, held)
                list.held = changed
                if (complete) HomeCache.markComplete(list.id, changed)
            }
            if (current) list.edit(catalog, scope.key, change)
        }
        list.invalidate(catalog, scope.key)
    }

    /** [list] with those of [songs] it does not hold before its rows. */
    fun withSongsFirst(songs: List<SongsModel>, list: List<SongsModel>): List<SongsModel> {
        if (songs.isEmpty()) return list
        val present = list.mapTo(HashSet()) { it.id }
        return songs.filter { present.add(it.id) } + list
    }

    /**
     * Replaces the in-memory library list and the stored one with [transform] applied to them,
     * only while the account [scope] was read for is still signed in and its data was not
     * cleared. Used after a change the account confirmed, such as a rename or a removal;
     * [added] is the id of the playlist or album the change put into the library.
     */
    fun editLibrary(
        context: Context,
        scope: HomeCache.Scope,
        added: String? = null,
        transform: (List<LibraryEntry>) -> List<LibraryEntry>,
    ): Boolean {
        var inMemory = false
        val changed = HomeCache.publish(context, scope.key, scope.generation) {
            inMemory = HomeCache.library != null
            HomeCache.library = HomeCache.library?.let(transform)
        }
        if (!changed) return false
        editedLibrary.tryEmit(added)
        // The next Library load shows the stored list first, so it needs the change as well.
        val app = context.applicationContext
        Thread({
            runCatching { storeLibrary(app, scope, inMemory, transform) }
                .onFailure { Log.w("Api", "saving the changed library failed", it) }
        }, "spotishit-library-edit").apply {
            isDaemon = true
            start()
        }
        return true
    }

    /**
     * Read and saved in one step, so the last of several changes is what stays. A list that was read
     * into memory after the change, which was not made there ([inMemory]), gets it as well.
     */
    private fun storeLibrary(app: Context, scope: HomeCache.Scope, inMemory: Boolean, transform: (List<LibraryEntry>) -> List<LibraryEntry>) {
        val catalog = HomeCache.persistent(app)
        HomeCache.underListLock {
            if (!inMemory) HomeCache.publish(app, scope.key, scope.generation) { HomeCache.library = HomeCache.library?.let(transform) }
            val stored = HomeCache.library ?: catalog.library(scope.key)?.let(transform)
            if (stored != null && HomeCache.isCurrent(app, scope.key, scope.generation)) catalog.saveLibrary(scope.key, stored)
        }
    }

    /**
     * Ends the shared result of the last library load after a change the account confirmed,
     * so the next Library load reads the account again instead of the five-minute copy. The
     * Add to playlist sheet reads its list again as well.
     */
    fun libraryChanged() {
        HomeCache.shared.library.invalidate()
        PlaylistPicker.outdated()
    }

    /** Like [libraryChanged], for the followed artists. */
    fun followedArtistsChanged() = HomeCache.shared.followedArtists.invalidate()
}
