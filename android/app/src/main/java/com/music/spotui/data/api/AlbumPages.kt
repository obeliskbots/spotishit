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
import com.metrolist.spotify.models.SpotifyArtist
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** The page of an album; see [Api.getAlbumPage]. */
internal fun albumPage(context: Context, albumName: String, artist: String, id: String): Flow<Response<AlbumPage>> = flow {
    AlbumPageCache.get(albumName, artist, id)?.let { page ->
        emit(Response.Success(page))
        return@flow
    }
    emit(Response.Loading())
    if (albumName.isBlank()) {
        emit(Response.Success(AlbumPage(emptyList(), AlbumDetails())))
        return@flow
    }
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
        emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    val song = AlbumPageCache.songOf(id)
    val ownId = if (song == null) id else Spotify.tracksMetadata(listOf(song)).getOrNull()?.firstOrNull()?.album?.id.orEmpty()
    val own = ownId.ifBlank { null }?.let { Spotify.album(it) }
    val gone = own != null && own.fold({ it.tracks?.items.isNullOrEmpty() }, ::saysNoSuchAlbum)
    val album = if (own != null && !gone) own else {
        val found = Spotify.search(
            if (artist.isBlank()) albumName else "$albumName $artist",
            types = listOf("album"),
            limit = 10,
        ).getOrElse {
            // A search that failed says nothing about the album, so the page offers another try.
            Log.e("Api", "getAlbumPage search failed", it)
            emit(Response.Error(it.message ?: "error"))
            return@flow
        }.albums?.items.orEmpty()
        // A release that has left the catalog is followed by another one of the same name and artist.
        val next = if (gone) successor(found, ownId, albumName, artist) else pickAlbum(found, albumName, artist)
        next?.id?.ifBlank { null }?.let { Spotify.album(it) } ?: own
    }
    if (album == null) {
        emit(Response.Success(AlbumPage(emptyList(), AlbumDetails())))
        return@flow
    }
    album.fold(
        onSuccess = { full ->
            val page = AlbumPage(full.tracks?.items.orEmpty().map { it.toSongModel(context) }, full.toAlbumDetails())
            if (page.songs.isNotEmpty()) AlbumPageCache.put(albumName, artist, page, id)
            emit(Response.Success(page))
        },
        onFailure = {
            Log.e("Api", "getAlbumSongs failed", it)
            emit(Response.Error(it.message ?: "error"))
        },
    )
}

/** Whether [error] is the catalog's answer about the album itself, not a lost connection or a refused request. */
private fun saysNoSuchAlbum(error: Throwable): Boolean =
    error is Spotify.SpotifyException && (error.graphQlError || error.incomplete || error.statusCode == 404)

private fun SpotifyAlbum.toAlbumDetails(): AlbumDetails = AlbumDetails(
    releaseDate = releaseDate.orEmpty(),
    precision = releaseDatePrecision.orEmpty().lowercase(),
    type = albumType.orEmpty().lowercase(),
    label = label.orEmpty(),
    copyrights = copyrights.mapNotNull { AlbumDetails.copyrightLine(it.text, it.type) }.distinct(),
    id = id,
    artists = artistDetails.map { AlbumArtist(it.name, it.id, it.smallPicture()) },
    // The answer gives these releases without their artist, who is the album's first one.
    moreBy = moreByArtist.map { it.toAlbumModel().copy(artists = artistDetails.firstOrNull()?.name.orEmpty()) },
)

/** The smallest profile picture that is still sharp at the size of a list row, or empty. */
private fun SpotifyArtist.smallPicture(): String =
    (images.filter { (it.width ?: 0) >= 150 }.minByOrNull { it.width ?: 0 } ?: images.firstOrNull())?.url.orEmpty()

/** The release of [candidates] with exactly this name and artist that stands in for the release [goneId]. */
private fun successor(candidates: List<SpotifyAlbum>, goneId: String, albumName: String, artist: String): SpotifyAlbum? {
    val names = artist.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    return candidates.firstOrNull { album ->
        album.id != goneId && album.name.equals(albumName, ignoreCase = true) &&
            album.artists.any { by -> names.any { it.equals(by.name, ignoreCase = true) } }
    }
}

/** The release of [candidates] that fits [albumName] and [artist] best. */
private fun pickAlbum(candidates: List<SpotifyAlbum>, albumName: String, artist: String): SpotifyAlbum? {
    val nameMatches = candidates.filter { it.name.equals(albumName, ignoreCase = true) }
    if (artist.isBlank()) return nameMatches.firstOrNull() ?: candidates.firstOrNull()
    val wantArtists = artist.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
    fun artistMatches(album: SpotifyAlbum): Boolean {
        val names = album.artists.joinToString(" ") { it.name }.lowercase()
        return wantArtists.any { names.contains(it) }
    }
    return nameMatches.firstOrNull(::artistMatches)
        ?: candidates.firstOrNull(::artistMatches)
        ?: nameMatches.firstOrNull()
        ?: candidates.firstOrNull()
}
