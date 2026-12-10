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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.isPreloadEnabled
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.update.NetworkNotice
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/**
 * Prepares the built-in Direct provider for the immediate next queue track when no stream
 * extension could prepare it.
 *
 * Direct can start a track from an asset preparation that was completed shortly before, so a
 * preparation made near the end of the current track lets the standby player start buffering.
 * Direct is rate-limited, so this is deliberately narrow: only the next queue row is
 * offered, only inside [WINDOW_MS] of the track boundary, and only after an extension standby for
 * that row failed. The following rows are not prepared; each row is considered when it becomes
 * the next one.
 */
object DirectPreload {

    private const val TAG = "SpotishitDirectPreload"

    /**
     * How long before the end of the current track the next track's Direct asset may be prepared.
     * Direct reuses a completed preparation for about a minute, so an earlier preparation would
     * expire before the boundary.
     */
    const val WINDOW_MS = 45_000L

    /** Shortest time between any two preparations, so a repeated offer never floods the endpoint. */
    internal const val MIN_INTERVAL_MS = 20_000L

    /** Shortest time before the same track may be prepared again. */
    internal const val TRACK_INTERVAL_MS = 25_000L

    /** Smallest Direct playback-cache copy that already serves the track without a new license. */
    private const val DIRECT_CACHE_BYTES = 32L * 1024L

    private val TRACK_ID = Regex("[A-Za-z0-9]{22}")

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "spotishit-direct-preload").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    /** One preparation check or request at a time. */
    private val pending = AtomicBoolean(false)

    @Volatile
    private var activeEntry: ProtectedPreparation.Entry? = null

    @Volatile
    private var lastTrackId = ""

    @Volatile
    private var lastOfferElapsedMs = 0L

    /** One Direct preparation attempt for a specific upcoming queue row. */
    class Offer {
        @Volatile internal var started = false
        @Volatile internal var entry: ProtectedPreparation.Entry? = null

        fun isReady(): Boolean = entry?.let {
            it.success && it.result?.isDone == true && SystemClock.elapsedRealtime() - it.completed in 0..WINDOW_MS
        } == true

        fun preparedAsset(): Any? {
            if (!isReady()) return null
            return runCatching { entry?.result?.get() }.getOrNull()
        }
    }

    /** The inputs of one offer, separated so the decision can be checked without a device. */
    internal data class Candidate(
        val trackId: String = "4WMdoLdaXyKO8cPjt5T0D1",
        val durationMs: Long = 180_000L,
        val playable: Boolean = true,
        val downloaded: Boolean = false,
        val directCached: Boolean = false,
        val pinnedElsewhere: Boolean = false,
        val directSwitchedOff: Boolean = false,
    )

    /** True when [remainingMs] is close enough to the boundary that Direct still reuses a preparation. */
    internal fun withinWindow(remainingMs: Long): Boolean = remainingMs in 1..WINDOW_MS

    /** True when [trackId] may be prepared again at [nowMs], given the last preparation. */
    internal fun mayOffer(nowMs: Long, trackId: String, lastTrackId: String, lastOfferElapsedMs: Long): Boolean {
        if (lastOfferElapsedMs == 0L) return true
        val sinceLast = nowMs - lastOfferElapsedMs
        if (sinceLast < MIN_INTERVAL_MS) return false
        return trackId != lastTrackId || sinceLast >= TRACK_INTERVAL_MS
    }

    /**
     * True when a Direct preparation could serve [candidate]: preloading is on, the protected
     * route is on, there is no network or Direct cooldown, and no local copy or other pinned
     * source already covers the track.
     */
    internal fun canPrepare(
        candidate: Candidate,
        preloadEnabled: Boolean = true,
        protectedEnabled: Boolean = true,
        offline: Boolean = false,
        directBackoff: Boolean = false,
        directPreparing: Boolean = false,
        bearerPresent: Boolean = true,
    ): Boolean =
        preloadEnabled && protectedEnabled && !offline && !directBackoff && !directPreparing &&
            bearerPresent && candidate.playable && candidate.durationMs > 0L &&
            TRACK_ID.matches(candidate.trackId) &&
            !candidate.downloaded && !candidate.directCached &&
            !candidate.pinnedElsewhere && !candidate.directSwitchedOff

    /**
     * Offers [song], the row after the current one, with [remainingMs] left on the current track.
     * Offers outside [WINDOW_MS] are ignored, so the caller may offer on every tick.
     */
    fun offer(context: Context, song: SongsModel, remainingMs: Long, offer: Offer, stillNext: BooleanSupplier) {
        if (offer.started || !withinWindow(remainingMs)) return
        if (DirectDeviceVerdict.unavailable(context)) return
        if (activeEntry?.result?.isDone == false) return
        if (!mayOffer(SystemClock.elapsedRealtime(), song.spotifyTrackId, lastTrackId, lastOfferElapsedMs)) return
        if (!pending.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        runCatching {
            worker.execute {
                try {
                    prepareIfEligible(appContext, song, offer, stillNext)
                } catch (error: Throwable) {
                    Log.i(TAG, "Direct preparation for '${song.title}' failed: ${error.javaClass.simpleName}")
                } finally {
                    pending.set(false)
                }
            }
        }.onFailure { pending.set(false) }
    }

    private fun prepareIfEligible(context: Context, song: SongsModel, offer: Offer, stillNext: BooleanSupplier) {
        val now = SystemClock.elapsedRealtime()
        if (!mayOffer(now, song.spotifyTrackId, lastTrackId, lastOfferElapsedMs)) return
        val bearer = NbStream.bearer()
        val pin = PluginRoutes.pinFor(context, song)
        val directId = ProviderDefaults.DIRECT_ID
        val excluded = PluginRoutes.switchedOffFor(context, song) + PluginRoutes.unplayableExclusions(song)
        val candidate = Candidate(
            trackId = song.spotifyTrackId,
            durationMs = song.durationMs.toLong(),
            playable = song.spotifyPlayable != false,
            downloaded = isDownloaded(context, song) || downloadedPathForQuery(context, song.url) != null,
            directCached = findSpotifyCachedPath(context, song, DIRECT_CACHE_BYTES) != null,
            pinnedElsewhere = pin is PluginRoutes.Pin.Unrouted ||
                (pin is PluginRoutes.Pin.Host && pin.providerId != directId),
            directSwitchedOff = directId in excluded,
        )
        val eligible = canPrepare(
            candidate = candidate,
            preloadEnabled = isPreloadEnabled(context),
            protectedEnabled = context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE)
                .getBoolean("enabled", true),
            offline = NetworkNotice.isOffline(context),
            directBackoff = PlaybackStart.isInBackoff() || PlaybackStart.isHttpRateLimited(),
            directPreparing = PlaybackStart.isDirectPreparing(),
            bearerPresent = bearer.isNotEmpty(),
        )
        if (!eligible || !stillNext.asBoolean) return
        offer.started = true
        lastTrackId = song.spotifyTrackId
        lastOfferElapsedMs = now
        val entry = ProtectedPreparation.request(
            context, song.spotifyTrackId, song.durationMs.toLong(), bearer,
            { Log.i(TAG, it) }, { Log.d(TAG, it) }, true,
        )
        activeEntry = entry
        offer.entry = entry
    }
}
