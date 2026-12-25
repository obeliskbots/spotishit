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

package com.music.spotui.di

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.currentStreamingQuality
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.isPreloadEnabled
import com.music.spotui.net.YouTubeSession
import com.music.spotui.podcast.Podcasts
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the address of a song that needs no extension: a file, a podcast episode, a copy that was
 * saved while it played, or a YouTube link that the listener opened. Addresses are kept in memory
 * until a source refuses them.
 *
 * [songOf] finds the song of a query, [savedCopyOf] its saved copy, and [cachingSource] makes the
 * reader that stores what it reads.
 */
internal class StreamAddresses(
    private val songOf: (query: String) -> SongsModel?,
    private val savedCopyOf: (Context, SongsModel) -> String?,
    private val cachingSource: (Context) -> CacheDataSource.Factory,
) {
    /** The addresses found so far, by query. */
    private val known = ConcurrentHashMap<String, String>()

    /**
     * Resolves the play URL for a query string. Uses a local file, the in-memory stream cache,
     * the captured playback cache, a downloaded file, and finally the YouTube player for an
     * explicit YouTube link. Suspends on IO; throws when nothing resolves.
     */
    suspend fun resolve(query: String, context: Context, forPlayback: Boolean = false): String {
        val appContext = context.applicationContext
        val song = songOf(query)
        val quality = currentStreamingQuality(context)

        // Local / downloaded / cache fast path
        if (appContext != null) {
            val localPath = query.takeIf { it.startsWith("file://") }?.removePrefix("file://")
                ?: query.takeIf { it.startsWith(".file") }?.removePrefix(".file")
            if (localPath != null && File(localPath).exists()) {
                return localPath
            }
        }

        // A podcast episode's address comes from the catalog, asked again after a rejected file.
        if (query.startsWith("episode:")) {
            return Podcasts.audioUrl(
                appContext ?: context,
                query.removePrefix("episode:").substringBefore('?'),
                refresh = true,
            )?.first ?: throw IllegalStateException("No audio file for $query")
        }

        val cachedUrl = known[query]
        if (cachedUrl != null) return cachedUrl

        // Spotify-captured cache file
        if (appContext != null && song != null) {
            savedCopyOf(appContext, song)?.let { return it }
        }
        val downloadedPath = appContext?.let { downloadedPathForQuery(it, query) }
        if (downloadedPath != null) {
            return downloadedPath
        }

        // An explicit YouTube link resolves through the YouTube player.
        val videoId = song?.url?.let { SongPlayer.videoIdFromYouTubeLink(it) } ?: SongPlayer.videoIdFromYouTubeLink(query)
        if (videoId != null) {
            val playback = resolveYtPlayback(videoId, quality.audioQuality, context)
            if (playback != null) {
                known[query] = playback.streamUrl
                if (!forPlayback) cacheIntro(playback.streamUrl, appContext ?: context)
                return playback.streamUrl
            }
        }

        throw IllegalStateException("Could not resolve a stream for $query")
    }

    /** Forgets that [query] plays from [url], when that is still its address. */
    fun forget(query: String, url: String) {
        known.remove(query, url)
    }

    /** Stores the first [PRELOAD_BYTES] of [url], so the song starts at once, when the listener lets songs load ahead. */
    fun cacheIntro(url: String, appContext: Context) {
        if (url.startsWith("http", ignoreCase = true) && isPreloadEnabled(appContext)) {
            runCatching {
                val dataSource = cachingSource(appContext).createDataSource()
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setLength(PRELOAD_BYTES)
                    .build()
                CacheWriter(dataSource, spec, null, null).cache()
            }.onFailure { error ->
                Log.d(TAG, "intro preload skipped: ${error.message}")
            }
        }
    }

    private suspend fun resolveYtPlayback(videoId: String, audioQuality: AudioQuality, context: Context): YTPlayerUtils.PlaybackData? {
        // Sets up the YouTube client on first use.
        YouTubeSession.prepare()
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return YTPlayerUtils.playerResponseForPlayback(videoId, null, audioQuality, connectivityManager).getOrNull()
    }

    private companion object {
        const val TAG = "SongPlayer"
        const val PRELOAD_BYTES = 1024L * 1024L
    }
}
