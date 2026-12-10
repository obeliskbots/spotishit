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

package com.music.spotui.ui.components

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.data.preferences.getSpotifyCachedEntries
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.update.NetworkNoticeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Alpha applied to track artwork, title, and artist when a track is unavailable offline. */
internal const val OFFLINE_UNAVAILABLE_ALPHA = 0.35f

/** Dims track content when the app is offline and the track has no complete local copy. */
internal fun Modifier.offlineUnavailableContent(unavailable: Boolean): Modifier =
    if (unavailable) graphicsLayer { alpha = OFFLINE_UNAVAILABLE_ALPHA } else this

@Composable
internal fun rememberDownloadedTrackIds(songs: List<SongsModel>): Set<Int>? {
    val context = LocalContext.current.applicationContext
    val revision by recognitionRevision().collectAsState()
    val saved by produceState<Set<Int>?>(null, songs, context, revision) {
        value = withContext(Dispatchers.IO) { downloadedTrackIds(context, songs) }
    }
    return saved
}

/**
 * Returns a reactive [State] holding the IDs of tracks in [songs] that cannot be played while
 * the device is completely offline. Reading `.value` inside each list row ensures visible items
 * recompose immediately when connectivity changes even inside reflection-wrapped lazy lists.
 */
@Composable
internal fun rememberOfflineUnavailableTrackIdsState(
    songs: List<SongsModel>,
    downloadedIds: Set<Int>? = null,
): State<Set<Int>> {
    val network by NetworkNoticeStore.state.collectAsState()
    val context = LocalContext.current.applicationContext
    val downloadRevision by recognitionRevision().collectAsState()
    val cacheRevision by PlaybackCache.cacheRevision.collectAsState()
    val offline = network.offline
    return produceState(
        initialValue = emptySet<Int>(),
        songs,
        downloadedIds,
        offline,
        downloadRevision,
        cacheRevision,
    ) {
        if (!offline || songs.isEmpty()) {
            value = emptySet()
            return@produceState
        }
        val computed = withContext(Dispatchers.IO) {
            val savedDownloads = downloadedIds ?: downloadedTrackIds(context, songs)
            val cacheEnabled = isSpotifyPlaybackCacheEnabled(context)
            val directEntries = if (cacheEnabled) {
                runCatching { getSpotifyCachedEntries(context) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val directSongIds = directEntries.mapTo(HashSet()) { it.song.id }
            val directSpotifyIds = directEntries.mapNotNullTo(HashSet()) {
                it.song.spotifyTrackId.takeIf { id -> id.isNotBlank() }
            }
            val completeExtensionIds = if (cacheEnabled) {
                PlaybackCache.completeSpotifyTrackIds(context)
            } else {
                emptySet()
            }
            val unavailable = offlineUnavailableTrackIds(
                offline = true,
                songs = songs,
                downloadedIds = savedDownloads,
                directCachedSongIds = directSongIds,
                directCachedSpotifyIds = directSpotifyIds,
                completeExtensionSpotifyIds = completeExtensionIds,
            )
            Log.i(
                "PlaybackCache",
                "offline availability: total=${songs.size} unavailable=${unavailable.size} " +
                    "downloads=${savedDownloads.size} direct=${directSongIds.size} completeExt=${completeExtensionIds.size}",
            )
            unavailable
        }
        value = computed
    }
}

/** Convenience wrapper returning the current set of offline-unavailable track IDs. */
@Composable
internal fun rememberOfflineUnavailableTrackIds(
    songs: List<SongsModel>,
    downloadedIds: Set<Int>? = null,
): Set<Int> = rememberOfflineUnavailableTrackIdsState(songs, downloadedIds).value

/** Pure helper returning song IDs that lack a complete offline copy when [offline] is true. */
internal fun offlineUnavailableTrackIds(
    offline: Boolean,
    songs: List<SongsModel>,
    downloadedIds: Set<Int>,
    directCachedSongIds: Set<Int>,
    directCachedSpotifyIds: Set<String>,
    completeExtensionSpotifyIds: Set<String>,
): Set<Int> {
    if (!offline || songs.isEmpty()) return emptySet()
    val unavailable = HashSet<Int>(songs.size)
    for (song in songs) {
        val url = song.url
        val isLocal = url.startsWith("content://") || url.startsWith("file://") || url.startsWith(".file")
        val sid = song.spotifyTrackId
        val playableOffline = isLocal ||
            song.id in downloadedIds ||
            song.id in directCachedSongIds ||
            (sid.isNotBlank() && (sid in directCachedSpotifyIds || sid in completeExtensionSpotifyIds))
        if (!playableOffline) {
            unavailable.add(song.id)
        }
    }
    return unavailable
}
