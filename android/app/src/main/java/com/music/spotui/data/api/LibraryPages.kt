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
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** What belongs to the account: its playlists and albums, the artists it follows and its profile. */
internal class LibraryPages(private val context: Context) {
    /** The playlists and albums of the library, below the shortcuts. */
    fun entries(force: Boolean): Flow<Response<List<LibraryEntry>>> = flow {
        val account = AccountRequest(context)
        // The saved library is shown only while the account it was read for is still current;
        // otherwise only the shortcuts, which hold no account data, are shown.
        var visibleCached = LibraryShortcuts.before(emptyList())
        // No change of the library is saved between the read and what memory holds after it.
        val cached = HomeCache.underListLock {
            val stored = account.catalog.library(account.key)
            val shown = account.publish {
                // Memory has a change of the listener before the saved list has it.
                visibleCached = LibraryShortcuts.before(HomeCache.library ?: stored.orEmpty())
                HomeCache.library = visibleCached
            }
            stored.takeIf { shown }
        }
        emit(Response.Success(visibleCached))
        if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
        val merged = HomeCache.shared.library.load(account.key, force, { entries ->
            if (account.publish { HomeCache.library = entries }) account.catalog.saveLibrary(account.key, entries)
        }) { fetchEntries(account) }
        if (merged != null && merged != visibleCached && account.isSameKey()) emit(Response.Success(merged))
    }

    private suspend fun fetchEntries(account: AccountRequest): List<LibraryEntry>? {
        if (!account.isSameKey() || !hasAccountToken(context)) return null
        val albums = fetchAllPages { offset -> catalogRequest(context) { Spotify.myAlbums(limit = 50, offset = offset) } }
            .getOrElse {
                Log.e("Api", "getLibrary album refresh incomplete", it)
                return null
            }
        if (!account.isSameKey()) return null
        val playlists = fetchAllPages { offset -> catalogRequest(context) { Spotify.myPlaylists(limit = 50, offset = offset) } }
            .getOrElse {
                Log.e("Api", "getLibrary playlist refresh incomplete", it)
                return null
            }
        if (!account.isSameKey()) return null
        val stored = LibraryShortcuts.without(account.catalog.library(account.key).orEmpty())
        if (!account.believesEmpty("albums", albums.isEmpty(), stored.any { !it.isPlaylist }) ||
            !account.believesEmpty("playlists", playlists.isEmpty(), stored.any { it.isPlaylist })
        ) return null
        val entries = playlists.map { playlist ->
            LibraryEntry(
                spotifyId = playlist.id,
                name = playlist.name,
                subtitle = "Playlist" + (playlist.owner?.displayName?.let { " • $it" } ?: ""),
                coverUri = playlist.images.firstOrNull()?.url ?: "",
                isPlaylist = true,
            )
        } + albums.map { it.libraryEntry() }
        // The pages are read by offset, so an entry added or moved while they are read can be
        // listed twice. Each entry is kept once; the Library list keys its rows by this id.
        return LibraryShortcuts.before(entries.distinctBy { it.spotifyId })
    }

    fun followedArtists(force: Boolean): Flow<List<ArtistsModel>> = flow {
        val account = AccountRequest(context)
        val cached = account.read({ account.catalog.followedArtists(account.key) })
        emit(cached.orEmpty())
        if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
        val models = HomeCache.shared.followedArtists.load(account.key, force, { account.catalog.saveFollowedArtists(account.key, it) }) {
            if (!account.isSameKey() || !SpotifyTokenProvider.ensureToken(context)) return@load null
            fetchAllPages { offset -> catalogRequest(context) { Spotify.myArtists(limit = 50, offset = offset) } }
                .onFailure { Log.e("Api", "getFollowedArtists failed; keeping cached data", it) }
                .getOrNull()?.takeIf { account.isSameKey() }?.map { it.toArtistModel() }
                ?.takeIf { account.believesEmpty("artists", it.isEmpty(), stored = !cached.isNullOrEmpty()) }
        }
        if (models != null && models != cached && account.isCurrent()) emit(models)
    }

    /** The name, picture and plan of the signed-in account. */
    fun account(force: Boolean): Flow<Response<AccountModel>> = flow {
        val account = AccountRequest(context)
        val cached = account.read({ account.catalog.account(account.key) })
        emitHeld(cached)
        if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
        var errorMessage = "Spotify not authenticated"
        val profile = HomeCache.shared.account.load(account.key, force, {
            HomeCache.saveAccount(context, account.key, account.generation, it)
        }) {
            if (!account.isSameKey() || !SpotifyTokenProvider.ensureToken(context)) return@load null
            catalogRequest(context) { Spotify.me() }.fold(
                onSuccess = { user ->
                    AccountModel(
                        name = user.displayName ?: user.id,
                        email = user.email ?: "",
                        imageUrl = user.images.firstOrNull()?.url ?: "",
                        plan = user.product?.replaceFirstChar { it.uppercase() } ?: "",
                    ).takeIf { account.isSameKey() }
                },
                onFailure = {
                    Log.e("Api", "getAccount failed", it)
                    errorMessage = it.message ?: "error"
                    null
                },
            )
        }
        if (!account.isSameKey()) return@flow
        if (profile != null && profile != cached) emit(Response.Success(profile))
        if (profile == null && cached == null) emit(Response.Error(errorMessage))
    }
}

/** The row of a saved album. */
internal fun SpotifyAlbum.libraryEntry(): LibraryEntry {
    val names = artists.joinToString(", ") { it.name }
    return LibraryEntry(
        spotifyId = id,
        name = name,
        subtitle = "Album • $names",
        coverUri = images.firstOrNull()?.url ?: "",
        isPlaylist = false,
        artists = names,
        firstArtist = artists.firstOrNull()?.name.orEmpty(),
        firstArtistId = artists.firstOrNull()?.id.orEmpty(),
    )
}

/** The shortcuts that head every library list: Liked Songs, Downloaded and Cached. */
internal object LibraryShortcuts {
    fun entries(): List<LibraryEntry> = listOf(
        LibraryEntry(
            spotifyId = HomeCache.LIKED_SONGS_ID,
            name = "Liked Songs",
            subtitle = "Playlist • Liked songs",
            coverUri = "https://misc.scdn.co/liked-songs/liked-songs-640.png",
            isPlaylist = true,
        ),
        LibraryEntry(
            spotifyId = HomeCache.DOWNLOADS_ID,
            name = "Downloaded",
            subtitle = "Available offline",
            coverUri = "",
            isPlaylist = true,
        ),
        LibraryEntry(
            spotifyId = HomeCache.CACHED_ID,
            name = "Cached",
            subtitle = "Plays offline",
            coverUri = "",
            isPlaylist = true,
        ),
    )

    /** The shortcuts and then [library], without rows that use the same ids, so the list never shows duplicates. */
    fun before(library: List<LibraryEntry>): List<LibraryEntry> = entries() + without(library)

    /** The rows of [library] that are not shortcuts. */
    fun without(library: List<LibraryEntry>): List<LibraryEntry> {
        val ids = entries().mapTo(HashSet()) { it.spotifyId }
        return library.filterNot { it.spotifyId in ids }
    }
}
