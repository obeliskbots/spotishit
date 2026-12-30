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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.PhonePlace
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.DownloadRequest
import com.music.spotui.stream.DownloadReuse
import com.music.spotui.stream.DownloadRows
import com.music.spotui.stream.DownloadRules
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.PublicFiles
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The songs that are being downloaded: one row for each, with its progress and the reason when it
 * failed, and the queue of a playlist or album.
 *
 * Requests start and end on the main thread in [scope]. [lengthOf] tells the length in milliseconds
 * that the player learned for a song, or 0; it is asked when the song itself has none.
 */
internal class SongDownloads(
    private val scope: CoroutineScope,
    private val lengthOf: (query: String) -> Int,
) {
    // Each request has a token in its row, so a late completion cannot clear a newer one.
    private val rows = DownloadRows()

    /** The songs that are being downloaded and how much of them is saved, by address. */
    private val running = ConcurrentHashMap<String, SongsModel>()
    private val percents = ConcurrentHashMap<String, Int>()

    /** Called when a row of the list of downloads changes. */
    var onChanged: (() -> Unit)? = null

    /** Why the last download failed; the source that failed sets it. */
    @Volatile
    var lastError: String? = null

    private var batchJob: Job? = null

    /** The songs that were stopped since their request began, for one that has not reached its source yet. */
    private val activeTokens = mutableMapOf<String, Long>()
    private val stopped = mutableSetOf<Long>()

    /** The songs of playlists and albums that wait for their turn, and those that had it and are on their way. */
    private val batchQueue = ArrayDeque<SongsModel>()
    private val batchOnTheWay: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Goes on with [batchQueue] when a song waits for its source. */
    private var batch: DownloadBoard.Queue? = null

    /** How much of [query] is saved, in percent, or -1. */
    fun progress(query: String): Int = percents[query] ?: -1

    fun updateProgress(query: String, bytesWritten: Long, totalBytes: Long) {
        rows.atWork(query, System.currentTimeMillis())
        if (totalBytes <= 0) return
        val percent = ((bytesWritten.toDouble() / totalBytes) * 100).toInt().coerceIn(0, 100)
        if (percents.computeIfPresent(query) { _, _ -> percent } != null) {
            DownloadActivity.progress(query, percent / 100f)
        }
    }

    /** Takes in what the download of [query] does now: it asks a source, or waits for one. */
    fun step(query: String, step: DownloadStep) {
        val atWorkUntil = when (step) {
            // Nobody knows how long the songs before it take, or when the phone has a connection again.
            is DownloadStep.InLine, DownloadStep.Offline -> System.currentTimeMillis() + OPEN_END_MS
            is DownloadStep.Waiting -> step.untilMs
            is DownloadStep.Asking, is DownloadStep.Refused -> System.currentTimeMillis()
        }
        rows.atWork(query, atWorkUntil)
        DownloadActivity.step(query, step)
    }

    fun isDownloading(query: String): Boolean {
        endOverdue()
        return rows.isDownloading(query)
    }

    /**
     * Whether a download of [query] is running or waiting in the playlist download queue, so a
     * second request for it would be refused. Main thread only.
     */
    fun isPending(query: String): Boolean =
        isDownloading(query) || query in batchOnTheWay || batchQueue.any { it.url == query }

    /** Whether [query] was asked for by itself and not as one of a playlist or album. */
    fun isAlone(query: String): Boolean = query !in batchOnTheWay && !DownloadActivity.inList(query)

    /** The short reason a row failed, or null when its last request did not fail. */
    fun failure(query: String): String? = rows.message(query)

    fun snapshot(): List<Pair<SongsModel, Int>> {
        endOverdue()
        return running.entries.map { (query, song) -> song to (percents[query] ?: 0) } +
            EpisodeDownloads.waiting().filterNot { running.containsKey(it.url) }.map { it to SongPlayer.WAITING }
    }

    /** Ends the row of [query], whose download the listener called off, without a result. */
    fun calledOff(query: String) {
        activeTokens.remove(query)?.let { stopped.remove(it) }
        rows.forget(query)
        running.remove(query)
        percents.remove(query)
        DownloadActivity.forget(query)
        onChanged?.invoke()
    }

    /**
     * Moves rows that have been downloading for longer than the row limit to failed and removes
     * them from the downloading list. A request that finishes later is ignored by the row.
     */
    private fun endOverdue() {
        val expired = rows.expire(System.currentTimeMillis(), DownloadRules.rowLimitMs())
        if (expired.isEmpty()) return
        expired.forEach { query ->
            activeTokens.remove(query)?.let { stopped.remove(it) }
            running.remove(query)
            percents.remove(query)
            DownloadActivity.finished(query, false)
        }
        onChanged?.invoke()
    }

    /**
     * Completes the request that holds [token]. The row is cleared only when the request is still the
     * current one; a late completion for an expired or replaced request changes nothing.
     */
    private fun finishRow(query: String, token: Long, saved: Boolean) {
        val message = if (saved) null else (lastError ?: "Download failed. Try again.")
        if (!rows.finish(query, token, saved, message)) return
        running.remove(query)
        percents.remove(query)
        DownloadActivity.finished(query, saved)
        onChanged?.invoke()
    }

    private fun showRow(query: String, song: SongsModel) {
        lastError = null
        running[query] = song
        percents[query] = 0
        DownloadActivity.running(query)
        onChanged?.invoke()
    }

    /**
     * Downloads one song. The request goes through [DownloadRequest.start], which tries a completed
     * local copy, the built-in Direct save for the track being played, and then the download plugins
     * in the Downloads order. [onComplete] is called once with the result, on the main thread.
     * A song that is already saved reports success at once, and a song that is already downloading
     * reports failure without starting a second request. A podcast episode is saved from its
     * publisher's file by [EpisodeDownloads], which keeps its own time.
     */
    fun start(song: SongsModel, context: Context, onComplete: (Boolean) -> Unit) {
        val appContext = context.applicationContext
        val query = song.url
        if (query.isBlank()) {
            lastError = "No playable source for this track"
            onComplete(false)
            return
        }
        endOverdue()
        val episode = EpisodeDownloads.isEpisode(query)
        val token = rows.begin(query, if (episode) DownloadRows.UNTIMED else System.currentTimeMillis())
        if (token == 0L) {
            onComplete(false)
            return
        }
        // An episode stays in the app's own storage, which needs no permission.
        activeTokens[query] = token
        val delivered = java.util.concurrent.atomic.AtomicBoolean()
        val finish: (Boolean) -> Unit = { ok ->
            if (delivered.compareAndSet(false, true)) {
                scope.launch(Dispatchers.Main.immediate) {
                    val current = activeTokens.remove(query, token)
                    val accepted = ok && token !in stopped && current
                    stopped.remove(token)
                    try { if (current) finishRow(query, token, accepted) }
                    finally { onComplete(accepted) }
                }
            }
        }
        fun live() = activeTokens[query] == token && token !in stopped && rows.isDownloading(query)
        // Publish the row before returning. A cancellation may arrive before dispatch.
        try {
            showRow(query, song)
        } catch (failure: Throwable) {
            finish(false)
            throw failure
        }
        scope.launch(Dispatchers.Main) {
            try {
            if (!live()) {
                finish(false)
                return@launch
            }
            KeptDownloads.wanted(appContext, query)
            if (!episode) PublicFiles.ask(appContext)
            // A download again keeps the saved file until the new one replaces it, so a saved
            // song is not treated as done.
            val again = PluginRoutes.isRedownload(query) && PluginRoutes.downloadRouted(query)
            val saved = !again && withContext(Dispatchers.IO) { isDownloaded(appContext, song) }
            if (saved || !live()) {
                finish(saved && live())
                return@launch
            }
            if (episode) {
                // Called off while the saved copies were looked at: nothing has begun yet.
                if (rows.isDownloading(query)) EpisodeDownloads.start(appContext, song, finish) else finish(false)
                return@launch
            }
            if (PlaylistFiles.needsOwnCopy(query)) {
                lastError = "No playable source for this track"
                finish(false)
                return@launch
            }
            val knownDuration = lengthOf(query)
            val resolved = if (song.durationMs <= 0 && knownDuration > 0) song.copy(durationMs = knownDuration) else song
            // With download sources installed, a complete Direct playback copy is saved at Direct's
            // place in the Downloads order, after the sources ahead of it (such as a lossless one).
            val reused = !PluginRoutes.downloadRouted(query) && withContext(Dispatchers.IO) {
                DownloadReuse.start(appContext, resolved, finish)
            }
                if (!reused && (!live() || !DownloadRequest.start(appContext, resolved, finish))) finish(false)
            } catch (failure: Throwable) {
                finish(false)
                if (failure is kotlinx.coroutines.CancellationException || failure is Error) throw failure
            }
        }
    }

    /**
     * Asks for a lossless copy of [song], which is saved in a lossy format (see
     * [PluginProviderBridge.upgrade]). The row shows the download while it
     * runs and ends as saved either way, because the song keeps its file when no lossless copy is
     * found. [onComplete] is called once on the main thread with true when the song now has a
     * lossless file, and with a note for the row when a source needs its sign-in renewed.
     */
    fun upgrade(song: SongsModel, context: Context, onComplete: (Boolean, String?) -> Unit) {
        val appContext = context.applicationContext
        val query = song.url
        val bridge = ProviderBridge.current() as? PluginProviderBridge
        if (query.isBlank() || bridge == null || EpisodeDownloads.isEpisode(query)) {
            onComplete(false, null)
            return
        }
        endOverdue()
        val token = rows.begin(query, System.currentTimeMillis())
        if (token == 0L) {
            onComplete(false, null)
            return
        }
        showRow(query, song)
        val started = bridge.upgrade(appContext, song) { upgraded, note ->
            finishRow(query, token, true)
            onComplete(upgraded, note)
        }
        if (!started) {
            finishRow(query, token, true)
            onComplete(false, null)
        }
    }

    /** Queues a playlist or album, whose songs are downloaded in their order, a few at a time. */
    fun startAll(songs: List<*>, context: Context) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.Main) {
            val queued = batchQueue.mapTo(HashSet()) { it.url }
            queued += batchOnTheWay
            songs.filterIsInstance<SongsModel>().filterTo(batchQueue) {
                it.url.isNotBlank() && queued.add(it.url) && !isDownloading(it.url)
            }
            if (batchJob?.isActive == true || batchQueue.isEmpty()) return@launch
            batchJob = scope.launch(Dispatchers.Main) {
                withContext(Dispatchers.IO) {
                    DownloadRecognition.snapshot(appContext, true)
                }
                if (batch == null) batch = DownloadBoard.Queue { goOn(appContext) }.also(DownloadActivity::attach)
                goOn(appContext)
            }
        }
    }

    /**
     * Begins with the next songs of [batchQueue] while fewer than [PhonePlace.songsAtOnce] of them are
     * at work. A song that waits for its source lets the following ones go ahead, up to [MOST_ON_THE_WAY]
     * of them. Main thread only.
     */
    private fun goOn(context: Context) {
        while (batchOnTheWay.size < MOST_ON_THE_WAY && batchOnTheWay.count { !DownloadActivity.standsBack(it) } < PhonePlace.songsAtOnce) {
            save(batchQueue.removeFirstOrNull() ?: return, context)
        }
    }

    private fun save(song: SongsModel, context: Context) {
        batchOnTheWay += song.url
        scope.launch(Dispatchers.Main) {
            try {
                val done = CompletableDeferred<Boolean>()
                start(song, context) { done.complete(it) }
                await(song.url, done)
            } finally {
                batchOnTheWay -= song.url
            }
            goOn(context)
        }
    }

    /**
     * Waits for the [result] of the download of [query] as long as that one is at work, also while its
     * source rests. False when it came to no end; an episode, which keeps its own time, is left to itself.
     * Main thread only.
     */
    suspend fun await(query: String, result: Deferred<Boolean>): Boolean {
        while (true) {
            withTimeoutOrNull(DownloadRules.rowLimitMs()) { result.await() }?.let { return it }
            if (EpisodeDownloads.isEpisode(query) || !isDownloading(query)) return false
        }
    }

    /**
     * Stops the downloads of the songs with addresses [urls]: songs waiting in the playlist
     * download queue are taken out of it, and plugin downloads in progress are ended as not saved.
     * Main thread only.
     */
    fun cancel(urls: Collection<String>) {
        if (urls.isEmpty()) return
        val wanted = urls.toHashSet()
        batchQueue.removeAll { it.url in wanted }
        val (episodes, songs) = wanted.partition { EpisodeDownloads.isEpisode(it) }
        episodes.forEach { EpisodeDownloads.cancel(it) }
        songs.mapNotNullTo(stopped) { activeTokens[it] }
        (ProviderBridge.current() as? PluginProviderBridge)?.cancelDownloads(songs)
    }

    private companion object {
        /** The most songs of playlists and albums on their way at once, nearly all of which wait for their source. */
        const val MOST_ON_THE_WAY = 100

        /** For so long a song that waits for its turn or for a connection counts as at work. */
        const val OPEN_END_MS = 6L * 60L * 60L * 1000L
    }
}
