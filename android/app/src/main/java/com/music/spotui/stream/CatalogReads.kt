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

package com.music.spotui.stream

import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.AppContext
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.net.ActiveNetwork
import com.music.spotui.threads.BlockingCalls

/**
 * Reads single catalog items for Java code that already runs on a background thread. Every read
 * waits for the answer and returns null when the item cannot be read or the answer takes too long.
 */
object CatalogReads {
    private const val TIMEOUT_MS = 12_000L

    @JvmStatic
    fun track(id: String): SpotifyTrack? = read { Spotify.track(id) }

    /** The catalog track [id] as an entry for the queue. */
    @JvmStatic
    fun song(id: String): SongsModel? = track(id)?.let(::songOf)

    /** The catalog tracks [ids] as entries for the queue, in their order and without unknown ones. */
    fun songs(ids: List<String>): List<SongsModel> {
        val found = ids.chunked(Spotify.TRACKS_PER_DECORATE)
            .flatMap { some -> read { Spotify.tracksMetadata(some) }.orEmpty() }
            .associateBy { it.id }
        return ids.mapNotNull { id -> found[id]?.let(::songOf) }
    }

    /** [track] as an entry for the queue, or null when it has no name. */
    internal fun songOf(track: SpotifyTrack): SongsModel? {
        if (track.name.isBlank()) return null
        val artists = track.artists.map { it.name }.filter { it.isNotBlank() }.joinToString(", ")
        return SongsModel(
            id = ("track:${track.id}".hashCode() and Int.MAX_VALUE),
            title = track.name,
            album = track.album?.name.orEmpty(),
            singer = artists,
            coverUri = track.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty(),
            url = SongPlayer.buildSpotifyPlayQuery(track.id, track.name, artists),
            spotifyTrackId = track.id,
            explicit = track.explicit,
            durationMs = track.durationMs,
        )
    }

    @JvmStatic
    fun album(id: String): SpotifyAlbum? = read { Spotify.album(id) }

    @JvmStatic
    fun artist(id: String): SpotifyArtist? = read { Spotify.artist(id) }

    @JvmStatic
    fun playlist(id: String): SpotifyPlaylist? = read { Spotify.playlist(id) }

    private fun <T : Any> read(request: suspend () -> Result<T>): T? =
        BlockingCalls.awaitOrNull(TIMEOUT_MS) {
            // A VPN that reaches nothing would keep the request waiting for the whole time.
            if (AppContext.get()?.let { ActiveNetwork.awaitSilent(it) } == true) return@awaitOrNull null
            // Just after the app has started no token is held yet, and a request without one fails at once.
            AppContext.get()?.let { SpotifyTokenProvider.ensurePublicCatalogToken(it) }
            request().getOrNull()
        }
}
