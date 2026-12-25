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
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifySavedTrack
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.podcast.Podcasts
import java.time.Instant

// The rows of Spotify's answers as the entries the app shows.

/** The number that stands for a catalog address in lists and saved settings. */
internal fun stableId(key: String): Int = key.hashCode() and 0x7fffffff

/** A playlist row as a track, carrying the time it was added to the playlist. Null for rows without a track. */
internal fun SpotifyPlaylistTrack.toPlaylistSong(context: Context): SongsModel? =
    track?.toSongModel(context)?.copy(addedAt = isoToEpochMillis(addedAt))

/** A row of Liked Songs as a track, carrying the time it was liked. */
internal fun SpotifySavedTrack.toLikedSong(context: Context): SongsModel =
    track.toSongModel(context).copy(addedAt = isoToEpochMillis(addedAt))

/**
 * Parses an ISO-8601 timestamp into epoch milliseconds. Returns null when it is missing,
 * unreadable, or the Unix epoch itself, which Spotify uses for generated playlists whose
 * tracks have no real add date.
 */
private fun isoToEpochMillis(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        ?.takeIf { it > 0L }
}

internal fun SpotifyTrack.toSongModel(context: Context): SongsModel {
    if (isLocal) localFileSong(context, uri.orEmpty())?.let { return it }
    Podcasts.songOf(this)?.let { return it }
    val singer = artists.joinToString(", ") { it.name }
    return SongsModel(
        id = stableId("track:$id"),
        title = name.take(128),
        album = album?.name ?: "",
        singer = singer,
        coverUri = album?.images?.firstOrNull()?.url ?: "",
        url = SongPlayer.buildSpotifyPlayQuery(id, name, singer),
        spotifyTrackId = id,
        explicit = explicit,
        durationMs = durationMs,
        spotifyPlayable = isPlayable,
    )
}

/** The row of the local file with the address [uri], with the picture of the copy on this phone. */
private fun localFileSong(context: Context, uri: String): SongsModel? =
    PlaylistFiles.songOf(uri, PlaylistFiles.find(context, uri)?.albumArtUri?.toString().orEmpty())

internal fun SpotifyAlbum.toAlbumModel(): AlbumsModel = AlbumsModel(
    id = stableId("album:$id"),
    artists = artists.joinToString(", ") { it.name },
    coverUri = images.firstOrNull()?.url ?: "",
    name = name,
    time = releaseDate ?: "",
    type = albumType.orEmpty(),
    spotifyId = id,
)

internal fun SpotifyArtist.toArtistModel(): ArtistsModel = ArtistsModel(
    name = name,
    coverUri = images.firstOrNull()?.url ?: "",
    id = id,
)

internal fun SpotifyHomeFeedItem.toHomeItem(): HomeItem? = when (this) {
    is SpotifyHomeFeedItem.Album -> HomeItem.Album(
        name = name,
        imageUrl = imageUrl ?: "",
        subtitle = artists.joinToString(", ") { it.name }.ifBlank { "Album" },
        artists = artists.joinToString(", ") { it.name },
        id = id,
    )
    is SpotifyHomeFeedItem.Artist -> HomeItem.Artist(
        name = name,
        imageUrl = imageUrl ?: "",
        id = id,
    )
    is SpotifyHomeFeedItem.Playlist -> HomeItem.Playlist(
        name = name,
        imageUrl = imageUrl ?: "",
        subtitle = about,
        id = id,
    )
    is SpotifyHomeFeedItem.LikedSongs -> HomeItem.LikedSongs
    // Shows and episodes appear under the Podcasts and Audiobooks filters (HomeFacets).
    is SpotifyHomeFeedItem.Show -> null
    is SpotifyHomeFeedItem.Episode -> null
}
