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

package com.music.spotui.update

import android.content.Context
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getSpotifyCachedEntries
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.Lang
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext


/**
 * Finds downloaded and playback-cached tracks on the device and starts playing them when the user
 * chooses "Play saved" on the Downloads screen.
 */
object NetworkSavedSongs {
    /** Returns true when at least one playable downloaded or cached copy exists on disk. */
    @JvmStatic
    fun hasSavedSongs(context: Context): Boolean {
        val app = context.applicationContext
        val hasDownload = runCatching {
            getDownloadedEntries(app).any { (song, path) ->
                !EpisodeDownloads.isEpisode(song.url) && DownloadFolder.present(context, path)
            }
        }.getOrDefault(false)
        if (hasDownload) return true
        if (!isSpotifyPlaybackCacheEnabled(app)) return false
        return getSpotifyCachedEntries(app).isNotEmpty() || completeTrackIds(app).isNotEmpty()
    }

    /** Returns all playable downloaded and cached tracks, deduplicated by song id. */
    suspend fun findSavedSongs(context: Context): List<SongsModel> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<Int, SongsModel>()
        getDownloadedEntries(context).forEach { (song, path) ->
            if (!EpisodeDownloads.isEpisode(song.url) && DownloadFolder.present(context, path)) {
                result[song.id] = song
            }
        }
        if (!isSpotifyPlaybackCacheEnabled(context)) return@withContext result.values.toList()

        val ids = completeTrackIds(context)
        val api = Api(context)
        val account = api.accountCacheKey()
        val cachedPlaylists = api.feedCache.library(account).orEmpty().asSequence()
            .filter { it.isPlaylist }
            .flatMap { api.feedCache.playlistSongs(account, it.spotifyId).orEmpty().asSequence() }
        val candidates = getSpotifyCachedEntries(context).asSequence().map { it.song } +
            (api.feedCache.likedSongs(account).orEmpty().asSequence() +
                HomeCache.playlistSongs.values.asSequence().flatten() + cachedPlaylists)
                .filter { it.spotifyTrackId in ids }
        for (song in candidates.distinctBy { it.id }) {
            if (song.id !in result && SongPlayer.hasCompleteOfflineStream(context, song)) {
                result[song.id] = song
            }
        }
        result.values.toList()
    }

    /**
     * Returns the songs that play from the playback cache without a connection and are not
     * downloads, newest first where the order is known: Spotify playback copies, then songs with a
     * complete extension cache copy whose details are known from [CachedSongIndex], Liked Songs or
     * a saved playlist. The Cached list in the Library shows them.
     */
    suspend fun findCachedSongs(context: Context): List<CachedSong> = withContext(Dispatchers.IO) {
        if (!isSpotifyPlaybackCacheEnabled(context)) return@withContext emptyList()
        val downloaded = getDownloadedEntries(context)
            .filter { DownloadFolder.present(context, it.second) }
            .mapTo(HashSet()) { it.first.id }
        val ids = completeTrackIds(context)
        val api = Api(context)
        val account = api.accountCacheKey()
        val cachedPlaylists = api.feedCache.library(account).orEmpty().asSequence()
            .filter { it.isPlaylist }
            .flatMap { api.feedCache.playlistSongs(account, it.spotifyId).orEmpty().asSequence() }
        val candidates = getSpotifyCachedEntries(context).asSequence().map { it.song } +
            (CachedSongIndex.all(context).asSequence() +
                api.feedCache.likedSongs(account).orEmpty().asSequence() +
                HomeCache.playlistSongs.values.asSequence().flatten() + cachedPlaylists)
                .filter { it.spotifyTrackId in ids }
        val result = LinkedHashMap<String, CachedSong>()
        for (song in candidates) {
            ensureActive()
            val key = song.spotifyTrackId.ifBlank { "id:" + song.id }
            if (key in result || song.id in downloaded) continue
            SongPlayer.completeOfflineSource(context, song)?.let { result[key] = CachedSong(song, it.name, it.tier) }
        }
        result.values.toList()
    }

    /** A song the playback cache holds in full, with the source of the copy and its quality tier when known. */
    data class CachedSong(val song: SongsModel, val source: String, val tier: String?)

    /** Starts the saved tracks queue or explains that no playable copy is available. */
    suspend fun playSavedSongs(context: Context, playerViewModel: PlayerViewModel) {
        val songs = findSavedSongs(context)
        if (songs.isEmpty()) {
            NetworkNotice.refreshSavedAvailability()
            Lang.toast(context, "No saved songs are available", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val first = songs[0]
        SongPlayer.registerSongs(songs)
        playerViewModel.updateQueue(songs)
        playerViewModel.updateSongState(
            first.coverUri,
            first.title,
            first.singer,
            true,
            first.id,
            0,
            first.album,
        )
        SongPlayer.playChosen(first.url, context)
    }

    private fun completeTrackIds(context: Context): Set<String> =
        PlaybackCache.cache(context).keys.asSequence()
            .filter { it.startsWith("extension|") && PlaybackCache.isFullyCached(context, it) }
            .mapNotNull(PlaybackCache::spotifyIdOf)
            .toSet()
}
