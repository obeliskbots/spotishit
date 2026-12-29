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

package com.music.spotui.ui.notification

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import android.util.LruCache
import com.bumptech.glide.Glide
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.CurrentSongState
import com.music.spotui.lockscreen.LockGlowPublisher
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * Keeps the covers that the media session attaches to its metadata: the one of the current song and
 * those next to it in the queue. [publish] shows the session's details again once the cover of the
 * current song is there.
 *
 * Runs on the main thread in [scope]; the images are read on a worker.
 */
internal class SessionCovers(
    private val context: Context,
    private val scope: CoroutineScope,
    private val state: CurrentSongState,
    private val publish: () -> Unit,
) {
    private companion object {
        const val TAG = "PlaybackService"

        /** Waits before each attempt to load the session cover while its track is current. */
        val COVER_RETRY_DELAYS_MS = longArrayOf(0L, 2_000L, 6_000L, 15_000L, 40_000L)

        /** Wait between the slow attempts that follow [COVER_RETRY_DELAYS_MS]. */
        const val COVER_SLOW_RETRY_MS = 60_000L

        /** Number of slow attempts while the same track stays current. */
        const val COVER_SLOW_RETRIES = 10
    }

    /** Cover images already loaded for the session, by normalized artwork URI. */
    private val covers = LruCache<String, ByteArray>(8)
    private var job: Job? = null
    private var jobKey: String? = null
    private var neighbourJob: Job? = null
    private var neighbourKeys: List<String> = emptyList()

    /** The address of the current song's cover, or null without one. */
    private fun currentKey(): String? = normalizeSessionArtworkUriString(state.coverUri.value)

    /** The loaded cover of the current track, or null while it is not loaded yet. */
    fun current(): ByteArray? {
        val key = currentKey() ?: return null
        return covers.get(key)
    }

    /** The address whose loaded cover has exactly the bytes [data], or null. */
    fun keyOf(data: ByteArray): String? =
        covers.snapshot().entries.firstOrNull { it.value.size == data.size && it.value.contentEquals(data) }?.key

    /**
     * Loads the current track's cover and publishes the metadata again with the image attached.
     * The lock screen and notification then show the cover as soon as it is decoded, without a
     * separate image request that could wait behind the previous track's (seen after skipping from
     * the lock screen).
     *
     * A cached copy in any size is used first. A download that fails (image requests on a mobile
     * network can take longer than the image loader's default socket timeout) is tried again a few
     * times while the track is still current, and again when the screen turns on. The covers of the
     * neighbouring queue entries are loaded at the same time, so a skip from the lock screen or the
     * next track finds its cover already decoded.
     */
    fun load(recheckCache: Boolean = false) {
        val key = currentKey() ?: return
        if (covers.get(key) != null) {
            prefetchNeighbours()
            LockGlowPublisher.cover(context, key, covers.get(key))
            return
        }
        if (jobKey == key && job?.isActive == true && !recheckCache) return
        job?.cancel()
        jobKey = key
        // The next songs' covers are loaded alongside this one, so a skip or the next track
        // finds its cover decoded even when this one is slow to arrive.
        prefetchNeighbours()
        job = scope.launch {
            for ((attempt, wait) in COVER_RETRY_DELAYS_MS.withIndex()) {
                if (wait > 0L) delay(wait)
                if (currentKey() != key) return@launch
                val bytes = runInterruptible(Dispatchers.IO) { coverBytes(key) }
                if (bytes != null) {
                    covers.put(key, bytes)
                    if (currentKey() == key) publish()
                    LockGlowPublisher.cover(context, key, bytes)
                    prefetchNeighbours()
                    return@launch
                }
                if (PhoneCovers.isMissing(key)) return@launch
                if (!NetworkNotice.isUnvalidatedOrOffline(context)) {
                    val tried = "attempt ${attempt + 1} of ${COVER_RETRY_DELAYS_MS.size}"
                    Log.w(TAG, "session cover not loaded ($tried) ${coverDiagnosis(key)}")
                }
            }
            // After the quick attempts, keep trying slowly while the track stays current and the
            // screen is on, so a cover that could not be loaded at the track change still appears.
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            repeat(COVER_SLOW_RETRIES) { slow ->
                delay(COVER_SLOW_RETRY_MS)
                if (currentKey() != key) return@launch
                if (power?.isInteractive == false) return@repeat
                val bytes = runInterruptible(Dispatchers.IO) { coverBytes(key) } ?: run {
                    val tried = "slow attempt ${slow + 1} of $COVER_SLOW_RETRIES"
                    Log.w(TAG, "session cover still not loaded ($tried) ${coverDiagnosis(key)}")
                    return@repeat
                }
                covers.put(key, bytes)
                publish()
                LockGlowPublisher.cover(context, key, bytes)
                return@launch
            }
        }
    }

    /** Looks once more for the cover of the current song when that is a song on the phone without one so far. */
    fun lookAgainOnPhone() {
        val key = currentKey() ?: return
        if (PhoneCovers.isOne(key) && covers.get(key) == null) load()
    }

    /**
     * A short description of why a cover could not be loaded, for the log: the image host,
     * whether a stored or cached copy exists, and the connection state. Contains no track names.
     */
    private fun coverDiagnosis(key: String): String {
        val host = runCatching { Uri.parse(key).host ?: Uri.parse(key).scheme }.getOrNull() ?: "?"
        val stored = PlaybackArtwork.existingArtwork(key) != null
        val variants = NowArtwork.cacheUrls(key).size
        val network = NetworkNoticeStore.state.value
        return "host=$host stored=$stored variants=$variants offline=${network.offline}"
    }

    /**
     * Loads the covers of the entries next to the current one into [covers]. An entry
     * whose cover address is not known yet has it looked up, and the queue change that follows
     * runs this again.
     */
    fun prefetchNeighbours() {
        val queue = state.queue.value
        val index = state.songIndex.value
        val neighbours = listOf(index + 1, index + 2, index - 1).mapNotNull { queue.getOrNull(it) }
        neighbours.filter { it.coverUri.isBlank() }.forEach { song ->
            ArtworkBackfill.resolveIfMissing(
                context,
                state,
                song.id,
                ArtworkBackfill.extractSpotifyTrackId(song),
                song.title,
                song.singer,
            )
        }
        val keys = neighbours
            .map { it.coverUri }
            .mapNotNull(::normalizeSessionArtworkUriString)
            .distinct()
            .filter { covers.get(it) == null }
        if (keys.isEmpty()) return
        if (neighbourJob?.isActive == true && neighbourKeys == keys) return
        neighbourJob?.cancel()
        neighbourKeys = keys
        neighbourJob = scope.launch {
            for (key in keys) {
                val bytes = runInterruptible(Dispatchers.IO) {
                    coverBytes(key, allowNetwork = !NetworkNotice.isPoorOrOffline(context))
                } ?: continue
                covers.put(key, bytes)
                // The track may have changed to this entry while its cover was loading.
                if (currentKey() == key) {
                    publish()
                    LockGlowPublisher.cover(context, key, bytes)
                }
            }
        }
    }

    /**
     * The JPEG bytes of the cover at [uri]. A cached copy of the same album image in another size
     * is accepted at once; otherwise the image is downloaded with a socket timeout long enough for
     * slow mobile networks.
     */
    private fun coverBytes(uri: String, allowNetwork: Boolean = true): ByteArray? {
        val manager = runCatching { Glide.with(context) }.getOrNull() ?: return null
        val bitmap = loadSessionCover(context, manager, uri, allowNetwork) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }
}
