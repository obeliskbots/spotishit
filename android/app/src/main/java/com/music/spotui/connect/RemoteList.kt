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
package com.music.spotui.connect

import android.content.Context
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.ListEnd
import com.music.spotui.podcast.Podcasts
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The songs of a list another device plays from, and the playlist or collection they belong to. */
internal data class RemoteList(val songs: List<SongsModel>, val context: SpotifyPlaybackContext?)

/** The item id Connect knows this queue entry by ([TrackUri.itemId]); empty when it is neither a song of the catalog nor an episode. */
internal val SongsModel.connectId: String
    get() = spotifyTrackId.ifBlank { url.takeIf(TrackUri::isEpisode).orEmpty() }

/** Loads the list that another Spotify app names in a command or in the account's playback state. */
internal fun interface RemoteListSource {
    /**
     * Loads [contextUri], or the songs [trackUris] when that address names no list this player can
     * load. [onList] is called with the list as far as it is known, and again when more of it has
     * loaded. It is not called when nothing could be loaded.
     */
    suspend fun load(contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit)

    /**
     * [load] for a list in which the song or episode [itemUri] is wanted: a list that is read page
     * by page is read until it holds it.
     */
    suspend fun loadAround(itemUri: String?, contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit) =
        load(contextUri, trackUris, onList)
}

/** What a Spotify list address names. */
internal sealed class RemoteListAddress {
    data class Playlist(val id: String) : RemoteListAddress()
    data class Album(val id: String) : RemoteListAddress()
    data class Artist(val id: String) : RemoteListAddress()
    data class Show(val id: String) : RemoteListAddress()
    data object LikedSongs : RemoteListAddress()

    companion object {
        /** Null for a single track and for lists that only Spotify can continue (a station, a search). */
        fun parse(uri: String?): RemoteListAddress? {
            val path = path(uri) ?: return null
            val id = path.getOrNull(1)?.takeIf(TrackUri::isValidTrackId)
            return when (path[0]) {
                "playlist" -> id?.let(::Playlist)
                "album" -> id?.let(::Album)
                "artist" -> id?.let(::Artist)
                "show" -> id?.let(::Show)
                "collection" -> if (path.size == 1 || path[1] == "tracks") LikedSongs else null
                else -> null
            }
        }

        /** The kind of list [uri] names ("playlist", "collection", "station"), without its id or owner, for the log. */
        fun kind(uri: String?): String = path(uri)?.firstOrNull()?.takeIf { it.isNotEmpty() } ?: "none"

        private fun path(uri: String?): List<String>? {
            val parts = uri?.split(':') ?: return null
            if (parts.size < 2 || parts[0] != "spotify") return null
            // Older addresses name the owner first: spotify:user:name:playlist:id.
            return if (parts[1] == "user" && parts.size > 3) parts.drop(3) else parts.drop(1)
        }
    }
}

/** Loads lists from the app's own catalog, with the same cached copies the app's screens use. */
internal class CatalogListSource(context: Context) : RemoteListSource {
    private val app = context.applicationContext

    override suspend fun load(contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit) =
        loadAround(null, contextUri, trackUris, onList)

    override suspend fun loadAround(
        itemUri: String?,
        contextUri: String?,
        trackUris: List<String>,
        onList: suspend (RemoteList) -> Unit,
    ) {
        // A list that finishes loading after another account signed in is not used.
        val account = HomeCache.scope(app)
        var delivered = false
        suspend fun deliver(list: RemoteList) {
            if (list.songs.isEmpty() || !HomeCache.isUnchanged(app, account.key, account.generation)) return
            delivered = true
            onList(list)
        }
        suspend fun follow(source: Flow<Response<List<SongsModel>>>?, list: SpotifyPlaybackContext?) {
            source?.collect { if (it is Response.Success) deliver(RemoteList(it.data, list)) }
        }
        runCatching {
            when (val address = RemoteListAddress.parse(contextUri)) {
                is RemoteListAddress.Playlist ->
                    follow(ListEnd.repository?.providePlaylistSongs(address.id), SpotifyPlaybackContext.playlist(address.id))
                RemoteListAddress.LikedSongs ->
                    follow(ListEnd.repository?.provideLikedSongs(), SpotifyPlaybackContext.likedSongs())
                is RemoteListAddress.Album ->
                    deliver(RemoteList(Spotify.album(address.id).getOrNull()?.tracks?.items.orEmpty().toSongs(), null))
                is RemoteListAddress.Artist ->
                    deliver(RemoteList(Spotify.artistTopTracks(address.id).getOrNull()?.tracks.orEmpty().toSongs(), null))
                is RemoteListAddress.Show -> deliver(RemoteList(episodesAround(address.id, itemUri), null))
                null -> Unit
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        if (delivered) return
        val named = trackUris.mapNotNull(TrackUri::itemId).distinct().take(MAX_NAMED_SONGS)
        val (episodes, tracks) = named.partition(TrackUri::isEpisode)
        val songs = tracks.chunked(Spotify.TRACKS_PER_DECORATE)
            .flatMap { ids -> Spotify.tracksMetadata(ids).getOrNull().orEmpty().toSongs() } + episodes(episodes)
        val byId = songs.associateBy { it.connectId }
        deliver(RemoteList(named.mapNotNull { byId[it] }, null))
    }

    /** The queue entries of the episodes [itemIds]; the catalog answers for one at a time. */
    private suspend fun episodes(itemIds: List<String>): List<SongsModel> = coroutineScope {
        val slots = Semaphore(EPISODES_AT_ONCE)
        itemIds.map { id ->
            async { slots.withPermit { Podcasts.episode(app, id.substringAfter(':')).getOrNull()?.song } }
        }.awaitAll().filterNotNull()
    }

    /** The episodes of a show, newest first, read as far as the one after [itemUri]; one page without it. */
    private suspend fun episodesAround(showId: String, itemUri: String?): List<SongsModel> {
        val show = Podcasts.show(app, showId).getOrNull()
        val wanted = TrackUri.itemId(itemUri)
        val found = LinkedHashMap<String, SongsModel>()
        var offset: Int? = 0
        while (offset != null) {
            val (page, next) = Podcasts.episodes(app, show, showId, offset).getOrNull() ?: break
            page.filter { it.playable }.forEach { found.putIfAbsent(it.song.url, it.song) }
            if (wanted == null || (wanted in found && found.keys.last() != wanted)) break
            offset = next
        }
        return found.values.toList()
    }

    private companion object {
        /** The most songs looked up one request at a time from a command that names them itself. */
        const val MAX_NAMED_SONGS = 200
        const val EPISODES_AT_ONCE = 6
    }
}

/** The songs of this list as the player queues them, with the ids the app's own lists use. */
internal fun List<SpotifyTrack>.toSongs(): List<SongsModel> = filter { TrackUri.isValidTrackId(it.id) }.map { track ->
    val singer = track.artists.joinToString(", ") { it.name }
    SongsModel(
        id = "track:${track.id}".hashCode() and Int.MAX_VALUE,
        title = track.name.take(128),
        album = track.album?.name.orEmpty(),
        singer = singer,
        coverUri = track.album?.images?.firstOrNull()?.url.orEmpty(),
        url = SongPlayer.buildSpotifyPlayQuery(track.id, track.name, singer),
        spotifyTrackId = track.id,
        explicit = track.explicit,
        durationMs = track.durationMs,
        spotifyPlayable = track.isPlayable,
    )
}
