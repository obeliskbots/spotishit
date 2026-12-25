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

package com.music.spotui.dj

import android.content.Context
import android.util.Log
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.threads.BlockingCalls
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformWhile

/**
 * Where the DJ and the playlist builder read songs from. Every function waits for the answer, so
 * they are called on background threads; a failed or late request gives an empty list.
 */
internal object DjSource {
    const val TAG = "SpotishitDJ"

    /** A playlist of the listener's library. */
    class Playlist(@JvmField val id: String, @JvmField val name: String)

    private var api: Api? = null

    /** Library entries that are lists of the app itself, not playlists. */
    private val APP_LISTS = setOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID, HomeCache.CACHED_ID)

    @Synchronized
    private fun api(context: Context): Api =
        api ?: Api(context.applicationContext).also { api = it }

    /** [song] as the DJ handles it, or null when it has no catalog id. */
    @JvmStatic
    fun fromModel(song: SongsModel?): DjTrack? {
        if (song == null || !DjTrack.valid(song.spotifyTrackId)) return null
        return DjTrack(song.spotifyTrackId, song.title, song.singer, song.album, song.coverUri, song.durationMs, song.explicit)
    }

    /** The queue id of the track [sid]. */
    @JvmStatic
    fun stableId(sid: String): Int = "track:$sid".hashCode() and 0x7fffffff

    /** [track] as a song of the queue. */
    @JvmStatic
    fun toModel(track: DjTrack): SongsModel = SongsModel(
        id = stableId(track.sid),
        title = track.title.take(128),
        album = track.album,
        singer = track.artist,
        coverUri = track.cover,
        url = SongPlayer.buildSpotifyPlayQuery(track.sid, track.title, track.artist),
        spotifyTrackId = track.sid,
        explicit = track.explicit,
        durationMs = track.durMs,
    )

    @JvmStatic
    fun liked(context: Context): List<DjTrack> = read("liked") {
        tracks(latest(140_000) { api(context).getLikedSongs() })
    }

    @JvmStatic
    fun radio(context: Context, seed: String): List<DjTrack> = read("radio") {
        tracks(BlockingCalls.await(25_000) { api(context).getRecommendations(listOf(seed)) })
    }

    @JvmStatic
    fun artistTop(context: Context, artist: String): List<DjTrack> = read("artist") {
        tracks(latest(45_000) { api(context).getArtistSongs(artist) })
    }

    @JvmStatic
    fun search(context: Context, query: String): List<DjTrack> = read("search") {
        tracks(latest(40_000) { api(context).searchTracks(query) })
    }

    @JvmStatic
    fun playlists(context: Context): List<Playlist> = read("library") {
        latest(60_000) { api(context).getLibrary() }
            .filter { it.isPlaylist && it.spotifyId.isNotEmpty() && it.spotifyId !in APP_LISTS }
            .map { Playlist(it.spotifyId, it.name) }
    }

    /** The first [max] songs of the playlist [id]. */
    @JvmStatic
    fun playlist(context: Context, id: String, max: Int): List<DjTrack> = read("playlist") {
        tracks(latest(50_000, enough = max) { api(context).getPlaylistSongs(id) }).take(max)
    }

    private fun tracks(songs: List<SongsModel>): List<DjTrack> = songs.mapNotNull(::fromModel)

    private fun <T> read(what: String, request: () -> List<T>): List<T> = try {
        request()
    } catch (error: Exception) {
        Log.w(TAG, "$what failed $error")
        emptyList()
    }

    /**
     * The last list a request answers with, waiting at most [timeoutMs]. Reading ends early at the
     * first list with [enough] rows. Throws when the request reported an error and no list.
     */
    private fun <T> latest(
        timeoutMs: Long,
        enough: Int = Int.MAX_VALUE,
        request: suspend () -> Flow<Response<List<T>>>,
    ): List<T> = BlockingCalls.await(timeoutMs) {
        var rows = emptyList<T>()
        var failure: String? = null
        request().transformWhile { answer ->
            emit(answer)
            answer !is Response.Success || answer.data.size < enough
        }.collect { answer ->
            when (answer) {
                is Response.Success -> rows = answer.data
                is Response.Error -> failure = answer.error
                is Response.Loading -> Unit
            }
        }
        failure?.let { if (rows.isEmpty()) error(it) }
        rows
    }
}
