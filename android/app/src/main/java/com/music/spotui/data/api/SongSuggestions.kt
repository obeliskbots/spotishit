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
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Songs to play after the songs [seedTrackIds]: the radio of the last one, then Spotify's own
 * recommendations for it, then popular songs of its artist and of related artists.
 */
internal suspend fun suggestedSongs(context: Context, seedTrackIds: List<String>): List<SongsModel> {
    if (NetworkNotice.isPoorOrOffline(context)) return emptyList()
    val seedId = seedTrackIds.filter { it.isNotBlank() }.distinct().lastOrNull() ?: return emptyList()
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return emptyList()
    Spotify.trackRadio(seedId).getOrNull()
        ?.filter { it.id != seedId }
        ?.takeIf { it.isNotEmpty() }
        ?.let { radio -> return radio.map { it.toSongModel(context) } }
    Log.w("Api", "track radio empty — trying native recommender")
    val native = Spotify.recommendedTracks(seedId).getOrNull().orEmpty().filter { it.id != seedId }
    if (native.size >= SongVariety.ENOUGH) return native.varied().map { it.toSongModel(context) }
    Log.w("Api", "native recommender gave ${native.size} songs — trying artist radio")
    val seedTrack = Spotify.track(seedId).getOrNull()
        ?: return native.varied().map { it.toSongModel(context) }.also { Log.w("Api", "getRecommendations: seed track unresolved") }
    return (native + artistRadio(seedTrack)).distinctBy { it.id }.varied().map { it.toSongModel(context) }
}

/**
 * Songs like the song [trackId], the most alike first: those that its radio and Spotify's own
 * recommendations both name, then the others of the two in turn. Without either it is what
 * [suggestedSongs] finds.
 */
internal suspend fun songsLike(context: Context, trackId: String): List<SongsModel> = coroutineScope {
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return@coroutineScope emptyList()
    val radio = async { Spotify.trackRadio(trackId).getOrNull().orEmpty() }
    val named = async { Spotify.recommendedTracks(trackId).getOrNull().orEmpty() }
    mostAlike(radio.await(), named.await()) { it.id }
        .filter { it.id != trackId }
        .map { it.toSongModel(context) }
        .ifEmpty { suggestedSongs(context, listOf(trackId)) }
}

/** What [first] and [second] have in common in the order of [first], then their other entries in turn. */
internal fun <T> mostAlike(first: List<T>, second: List<T>, id: (T) -> String): List<T> {
    val common = second.mapTo(HashSet(), id)
    val both = first.filter { id(it) in common }
    val inTurn = (0 until maxOf(first.size, second.size)).flatMap { listOfNotNull(first.getOrNull(it), second.getOrNull(it)) }
    return (both + inTurn).distinctBy(id)
}

private fun List<SpotifyTrack>.varied(): List<SpotifyTrack> =
    SongVariety.spread(this) { it.artists.firstOrNull()?.id }

private suspend fun artistRadio(seedTrack: SpotifyTrack): List<SpotifyTrack> {
    val seedArtistId = seedTrack.artists.firstOrNull()?.id ?: return emptyList()
    val songs = mutableListOf<SpotifyTrack>()
    val seen = mutableSetOf(seedTrack.id)
    suspend fun addSongsOf(artistId: String, most: Int) {
        Spotify.artistTopTracks(artistId).getOrNull()?.tracks.orEmpty().asSequence()
            .filter { it.id.isNotEmpty() && seen.add(it.id) }
            .take(most)
            .forEach { songs.add(it) }
    }
    addSongsOf(seedArtistId, most = 10)
    Spotify.artistRelatedArtists(seedArtistId).getOrNull().orEmpty().take(6)
        .filter { it.id.isNotEmpty() }
        .forEach { addSongsOf(it.id, most = 5) }
    return songs.shuffled().take(30)
}
