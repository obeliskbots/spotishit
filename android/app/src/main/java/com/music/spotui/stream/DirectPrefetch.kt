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

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.di.SongPlayer
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores complete playback-cache copies of tracks that only Direct can serve, before they are
 * played. Runs only while the spread setting in Spotify accounts is on.
 *
 * The predictive cache offers a track here when Direct is the first source in the Playback order
 * that can serve it, for example after NoteBurner reported that it does not have the track. Each
 * copy needs one licence request, so the work is paced by the per-account budget of
 * [SpotifyAccountPool]: tracks wait in a short priority list and one worker takes them one at a
 * time whenever an account has budget left. When the account Direct uses has spent its budget,
 * Direct moves to another account that has budget, so the requests are spread across every
 * account.
 *
 * A copy is the same file a played track leaves behind (see [DirectEagerCache]), so a later tap
 * plays it from disk without a licence request. Work pauses while a tapped track is starting,
 * while Direct playback is waiting after a rate limit, and on a poor or absent connection.
 */
object DirectPrefetch {

    private const val TAG = "SpotishitDirectPrefetch"

    /** Most tracks waiting at once. Lower-priority offers beyond this are dropped. */
    private const val MAX_WAITING = 48

    /** How long an offer stays useful before it is dropped unprocessed. */
    private const val OFFER_LIFETIME_MS = 20L * 60L * 1000L

    /** A track that failed is not offered again for this long. */
    private const val FAILURE_RETRY_MS = 6L * 60L * 60L * 1000L

    /** A track Spotify refused to license is not offered again for this long. */
    private const val REFUSAL_RETRY_MS = 24L * 60L * 60L * 1000L

    /** Wait after a rate limit that did not let Direct move to another account. */
    private const val RATE_LIMIT_PAUSE_MS = 2L * 60L * 1000L

    /** Longest single wait of the worker, so new conditions are noticed. */
    private const val MAX_IDLE_MS = 30_000L

    private val TRACK_ID = Regex("[A-Za-z0-9]{22}")
    private val RETRY_AFTER = Regex("retry-after=\\[(\\d+)]", RegexOption.IGNORE_CASE)
    private val HTTP_STATUS = Regex("HTTP (\\d{3})")

    /** Priority of an offer; lower values are processed first. */
    enum class Priority { NEXT, QUEUE, VISIBLE, CONTEXT, PREDICT }

    private class Offer(
        val song: SongsModel,
        val priority: Priority,
        val work: BackgroundBudget.Work,
        val offeredAtMs: Long,
        val sequence: Long,
    )

    private val lock = Object()
    private val waiting = LinkedHashMap<String, Offer>()
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private var sequence = 0L

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var pausedUntilMs = 0L

    @Volatile
    private var appContext: Context? = null

    /** Counts for diagnostics: committed, failed, refused, rate-limited. */
    private val stats = ConcurrentHashMap<String, Int>()

    /** Shortest gap between two log lines that give the same reason for waiting. */
    private const val WAIT_LOG_GAP_MS = 5L * 60L * 1000L

    @Volatile
    private var lastWaitReason = ""

    @Volatile
    private var lastWaitLogMs = 0L

    /**
     * True when Direct background copies may be made at all: the spread setting is on, the
     * Direct route is on and usable on this device, and the playback cache is enabled.
     */
    @JvmStatic
    fun enabled(context: Context): Boolean {
        val app = context.applicationContext
        if (!SpotifyAccountPool.spreadPrefetch(app)) return false
        if (!isSpotifyPlaybackCacheEnabled(app)) return false
        if (!app.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE).getBoolean("enabled", true)) return false
        return !DirectDeviceVerdict.unavailable(app)
    }

    /**
     * Offers [song] for a background copy. Returns true when the track is waiting or already
     * being copied, false when it does not qualify. Never blocks.
     */
    @JvmStatic
    fun offer(context: Context, song: SongsModel, priority: Priority, work: BackgroundBudget.Work): Boolean {
        val trackId = song.spotifyTrackId
        if (!TRACK_ID.matches(trackId) || song.durationMs <= 0 || song.spotifyPlayable == false) return false
        val app = context.applicationContext
        appContext = app
        if (!enabled(app)) return false
        val now = System.currentTimeMillis()
        if ((failedUntil[trackId] ?: 0L) > now) return false
        if (DirectDownload.noKey(app, trackId)) return false
        synchronized(lock) {
            val existing = waiting[trackId]
            if (existing != null && existing.priority <= priority) return true
            waiting[trackId] = Offer(song, priority, work, now, ++sequence)
            trim(now)
            lock.notifyAll()
        }
        ensureWorker()
        return true
    }

    /** Short diagnostic summary for logs. */
    fun summary(): String = synchronized(lock) {
        "waiting=${waiting.size} " + stats.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
    }

    private fun trim(now: Long) {
        waiting.entries.removeIf { now - it.value.offeredAtMs > OFFER_LIFETIME_MS }
        while (waiting.size > MAX_WAITING) {
            val worst = waiting.values.maxWithOrNull(compareBy<Offer> { it.priority }.thenBy { -it.sequence }) ?: break
            waiting.remove(worst.song.spotifyTrackId)
        }
    }

    private fun ensureWorker() {
        synchronized(lock) {
            if (worker?.isAlive == true) return
            worker = Thread({ loop() }, "spotishit-direct-prefetch").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
                start()
            }
        }
    }

    private fun loop() {
        while (true) {
            val context = appContext ?: return
            val next = synchronized(lock) {
                trim(System.currentTimeMillis())
                if (waiting.isEmpty()) {
                    lock.wait(MAX_IDLE_MS)
                    if (waiting.isEmpty()) {
                        // Cleared under the lock, so an offer made after this point starts a
                        // new worker.
                        worker = null
                        return
                    }
                }
                waiting.values.minWithOrNull(compareBy<Offer> { it.priority }.thenBy { -it.sequence })
            } ?: continue
            val wait = blockedForMs(context, next)
            if (wait == DROPPED) continue
            if (wait > 0L) {
                synchronized(lock) { lock.wait(wait.coerceAtMost(MAX_IDLE_MS)) }
                continue
            }
            when (val slot = SpotifyAccountPool.reserveDirectPrefetch(context) { mayMoveAccount() }) {
                is SpotifyAccountPool.DirectSlot.Off -> {
                    synchronized(lock) {
                        waiting.clear()
                        worker = null
                    }
                    return
                }
                is SpotifyAccountPool.DirectSlot.Wait -> {
                    noteWait("no account has licence budget left (next in ${(slot.waitMs + 999L) / 1000L} s)")
                    synchronized(lock) { lock.wait(slot.waitMs.coerceAtMost(MAX_IDLE_MS)) }
                    continue
                }
                is SpotifyAccountPool.DirectSlot.Granted -> Unit
            }
            synchronized(lock) { waiting.remove(next.song.spotifyTrackId) }
            runCatching { copy(context, next) }
                .onFailure { Log.i(TAG, "Direct background copy stopped: ${it.javaClass.simpleName}") }
        }
    }

    /** Returned by [blockedForMs] when the offer no longer qualifies and was removed. */
    private const val DROPPED = -1L

    /**
     * Milliseconds the worker should wait before working on [offer], 0 when it may start now, or
     * [DROPPED] when the offer no longer qualifies and was removed.
     */
    private fun blockedForMs(context: Context, offer: Offer): Long {
        val now = System.currentTimeMillis()
        if (!enabled(context)) {
            noteWait("switched off")
            return MAX_IDLE_MS
        }
        if (pausedUntilMs > now) {
            noteWait("paused after a rate limit")
            return pausedUntilMs - now
        }
        if (NetworkNotice.isPoorOrOffline(context)) {
            noteWait("poor or no connection")
            return MAX_IDLE_MS
        }
        if (!BackgroundBudget.allows(context, offer.work)) {
            synchronized(lock) { waiting.remove(offer.song.spotifyTrackId) }
            noteWait("${offer.work} work not allowed now (battery, data or heat)")
            return DROPPED
        }
        if (PlaybackStart.isInBackoff() || PlaybackStart.isHttpRateLimited()) {
            noteWait("Direct playback is waiting after a refusal or rate limit")
            return 2_000L
        }
        if (SongPlayer.awaitingStart || PlaybackStart.isDirectPreparing()) return 2_000L
        if (alreadyServed(context, offer.song)) {
            synchronized(lock) { waiting.remove(offer.song.spotifyTrackId) }
            return DROPPED
        }
        return 0L
    }

    /**
     * Logs why the worker is holding back, once per reason within [WAIT_LOG_GAP_MS], so a log
     * shows why queued tracks were not copied.
     */
    private fun noteWait(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (reason == lastWaitReason && now - lastWaitLogMs < WAIT_LOG_GAP_MS) return
        lastWaitReason = reason
        lastWaitLogMs = now
        Log.i(TAG, "Direct background copies waiting: $reason; ${summary()}")
    }

    /** Moving Direct to another account is safe only while no Direct start is being prepared. */
    private fun mayMoveAccount(): Boolean =
        !SongPlayer.awaitingStart && !PlaybackStart.isDirectPreparing()

    /**
     * True when the song needs no background copy: it is saved, already copied, or it is the
     * song now playing, whose own playback keeps a copy without a second licence request.
     */
    private fun alreadyServed(context: Context, song: SongsModel): Boolean =
        SongPlayer.currentRequest.endsWith(song.spotifyTrackId) ||
            isDownloaded(context, song) || downloadedPathForQuery(context, song.url) != null ||
            DirectEagerCache.cached(context, song)

    private fun copy(context: Context, offer: Offer) {
        val song = offer.song
        val trackId = song.spotifyTrackId
        if (alreadyServed(context, song)) return
        val started = System.nanoTime()
        val workspace = File(context.noBackupFilesDir, "direct-prefetch")
        try {
            // An account Direct was just moved to needs its playback session before the request.
            if (PlaybackAccounts.configured() && !PlaybackAccounts.await(context) { true }) {
                throw java.io.IOException("Direct playback session is not ready")
            }
            val wav = DirectSave.decrypt(context, song, trackId, song.durationMs.toLong(), 0L, workspace, started)
            val decodedMs = DirectEagerCache.commitDecoded(context, song, wav)
            count("committed")
            Log.i(
                TAG,
                "Direct background copy of '${song.title}' (${offer.priority}) stored; " +
                    "decodedMs=$decodedMs elapsedMs=${(System.nanoTime() - started) / 1_000_000L} ${summary()}",
            )
        } catch (error: Throwable) {
            handleFailure(context, trackId, song.title, error)
        } finally {
            workspace.listFiles()?.forEach { it.delete() }
        }
    }

    private fun handleFailure(context: Context, trackId: String, title: String, error: Throwable) {
        val message = generateSequence(error) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
        val status = HTTP_STATUS.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val now = System.currentTimeMillis()
        // Entries whose retry time has passed are dropped, so the table holds only tracks that are
        // still waiting and does not keep one entry for every track that ever failed.
        failedUntil.values.removeIf { it <= now }
        when (status) {
            429 -> {
                count("rate-limited")
                val retryAfterMs = RETRY_AFTER.find(message)?.groupValues?.get(1)?.toLongOrNull()?.times(1000L) ?: 0L
                val moved = SpotifyAccountPool.onDirectRateLimited(context, retryAfterMs)
                if (!moved) pausedUntilMs = now + maxOf(retryAfterMs, RATE_LIMIT_PAUSE_MS)
                Log.i(TAG, "Direct background copy of '$title' was rate limited; moved=$moved")
            }
            401, 403 -> {
                count("refused")
                failedUntil[trackId] = now + REFUSAL_RETRY_MS
                Log.i(TAG, "Direct background copy of '$title' was refused with HTTP $status")
            }
            else -> {
                count("failed")
                failedUntil[trackId] = now + FAILURE_RETRY_MS
                Log.i(TAG, "Direct background copy of '$title' failed: ${error.javaClass.simpleName} ${message.take(160)}")
            }
        }
    }

    private fun count(name: String) {
        stats.merge(name, 1, Int::plus)
    }
}
