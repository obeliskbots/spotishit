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
import com.metrolist.spotify.models.SpotifySearchResult
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.podcast.Podcasts
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** The songs of the catalog that match [query]. */
internal fun searchedSongs(context: Context, query: String): Flow<Response<List<SongsModel>>> = flow {
    emit(Response.Loading())
    if (query.isBlank()) {
        emit(Response.Success(emptyList()))
        return@flow
    }
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
        emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    Spotify.search(query, types = listOf("track"), limit = 30).fold(
        onSuccess = { found -> emit(Response.Success(found.tracks?.items.orEmpty().map { it.toSongModel(context) })) },
        onFailure = {
            Log.e("Api", "searchTracks failed", it)
            emit(Response.Error(it.message ?: "error"))
        },
    )
}

/** Everything that matches [query]; the downloaded songs that do while the device is offline. */
internal fun searchedEverything(context: Context, query: String): Flow<Response<SearchResults>> = flow {
    if (query.isBlank()) {
        emit(Response.Success(SearchResults()))
        return@flow
    }
    if (NetworkNotice.isOffline(context)) {
        val words = query.trim().split(Regex("\\s+"))
        val saved = getDownloadedSongs(context).filter { song ->
            val text = "${song.title} ${song.singer} ${song.album}"
            words.all { text.contains(it, ignoreCase = true) }
        }
        emit(Response.Success(SearchResults(songs = saved)))
        return@flow
    }
    emit(Response.Loading())
    if (!hasCatalogToken(context)) {
        emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    catalogRequest(context) { Spotify.search(query, types = listOf("track", "album", "artist"), limit = 20) }.fold(
        onSuccess = { emit(Response.Success(it.toResults(context))) },
        onFailure = {
            Log.e("Api", "searchEverything failed", it)
            emit(Response.Error(it.message ?: "error"))
        },
    )
}

private fun SpotifySearchResult.toResults(context: Context): SearchResults = SearchResults(
    songs = tracks?.items.orEmpty().map { it.toSongModel(context) },
    albums = albums?.items.orEmpty().map { it.toAlbumModel() },
    artists = artists?.items.orEmpty().map { it.toArtistModel() },
    shows = shows.map { PodcastModel(it.id, it.name, it.publisher, it.imageUrl.orEmpty()) },
    episodes = episodes.map { Podcasts.songOf(it) },
)
