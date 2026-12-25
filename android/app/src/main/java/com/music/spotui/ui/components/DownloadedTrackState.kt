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

/**
 * The last answers of [rememberDownloadedTrackIds] and [rememberOfflineUnavailableTrackIdsState]
 * for the most recent lists. A list shown again, for example when Now Playing closes over it,
 * starts from its last answer instead of an empty one: its rows keep their look instead of
 * brightening and fading again, and the saved files are not read again while nothing changed.
 * A key holds the list's song ids and the download and cache revisions, so a new download, a
 * removed one or a new cache entry is read afresh.
 */
internal object TrackStateMemo {
    private const val SIZE = 12

    /** What a remembered answer is for: the songs with [ids], in the state of these revisions. */
    internal class Key(private val kind: String, private val ids: IntArray, private val downloads: Int, private val cache: Int) {
        private val hash = 31 * (31 * (31 * kind.hashCode() + ids.contentHashCode()) + downloads) + cache

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean = this === other ||
            other is Key && hash == other.hash && kind == other.kind && downloads == other.downloads &&
            cache == other.cache && ids.contentEquals(other.ids)
    }

    private val answers = object : LinkedHashMap<Key, Set<Int>>(SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Set<Int>>?): Boolean = size > SIZE
    }

    @Synchronized
    fun get(key: Key): Set<Int>? = answers[key]

    @Synchronized
    fun put(key: Key, value: Set<Int>) {
        answers[key] = value
    }

    @Synchronized
    fun clear() = answers.clear()
}

/**
 * An answer about a list that grows at its end, as a long playlist does while its pages load. Only the
 * songs that were added are asked about; a list that changed otherwise is asked about as a whole.
 */
internal class GrowingAnswer {
    private var known = emptyList<SongsModel>()
    private var ids = emptySet<Int>()

    @Synchronized
    fun of(songs: List<SongsModel>, ask: (List<SongsModel>) -> Set<Int>): Set<Int> {
        val grown = songs.size >= known.size && known.indices.all { songs[it] === known[it] }
        ids = if (grown) ids + ask(songs.subList(known.size, songs.size)) else ask(songs)
        known = songs
        return ids
    }
}

private fun idsOf(songs: List<SongsModel>) = IntArray(songs.size) { songs[it].id }

@Composable
internal fun rememberDownloadedTrackIds(songs: List<SongsModel>): Set<Int>? {
    val context = LocalContext.current.applicationContext
    val revision by recognitionRevision().collectAsState()
    val key = remember(songs, revision) { TrackStateMemo.Key("saved", idsOf(songs), revision, 0) }
    val answer = remember(revision) { GrowingAnswer() }
    val saved by produceState(TrackStateMemo.get(key), key, context) {
        TrackStateMemo.get(key)?.let { value = it; return@produceState }
        val read = withContext(Dispatchers.IO) { answer.of(songs) { downloadedTrackIds(context, it) } }
        TrackStateMemo.put(key, read)
        value = read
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
    val key = remember(songs, downloadRevision, cacheRevision) {
        TrackStateMemo.Key("offline", idsOf(songs), downloadRevision, cacheRevision)
    }
    return produceState(
        initialValue = if (offline) TrackStateMemo.get(key) ?: emptySet() else emptySet(),
        key,
        offline,
    ) {
        if (!offline || songs.isEmpty()) {
            value = emptySet()
            return@produceState
        }
        TrackStateMemo.get(key)?.let {
            value = it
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
        TrackStateMemo.put(key, computed)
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
