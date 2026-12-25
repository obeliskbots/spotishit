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
package com.music.spotui.cache

import android.content.Context
import android.util.Log
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.update.NetworkNotice
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The library lane: whole copies of Liked Songs and frequent playlists for Sidify, which requests a
 * licence per track.
 *
 * The regular library pass never reaches Sidify: it requests a licence for every song, so
 * library rows were left out of its prefetching. With Prefetch across accounts on, this lane
 * prepares whole songs one at a time, each on an account that still has its library
 * allowance ([SpotifyAccountPool.LIBRARY_PER_HOUR], at least
 * [SpotifyAccountPool.LIBRARY_MIN_GAP_MS] apart), and sleeps while none has. It has a thread of its
 * own while songs are left.
 */
internal class LicenceLane(
    private val queue: PrefetchQueue,
    private val copies: SongCopies,
    private val listener: ListenerTurn,
) {
    /** Songs waiting in the lane, in the order they are prepared. */
    private val songs = LinkedBlockingDeque<SongsModel>()
    private val running = AtomicBoolean(false)

    /**
     * Fills the lane with [liked] songs, then those of [playlists], and starts it. Songs that the
     * source ahead of Sidify in the order is known not to carry come first, because a tap on them
     * would otherwise wait for that source to answer.
     */
    fun fill(context: Context, liked: List<SongsModel>, playlists: List<SongsModel>) {
        val tier = PluginRoutes.playbackTier(context)
        val mayAsk = SpotifyAccountPool.libraryWaitMs(context, SpotifyAccountPool.SIDIFY_ID) >= 0L
        val ahead = if (mayAsk) sourcesAhead(context, tier) else null
        if (ahead == null) {
            songs.clear()
            return
        }
        val host = PluginRoutes.host()
        val (missingAhead, rest) = (liked + playlists).cacheable().partition { song ->
            val track = PluginRoutes.descriptor(song, tier, pinned = false)
            ahead.isNotEmpty() && host != null && ahead.all { host.dispatcher.isKnownUnavailable(it, track) }
        }
        val ordered = (missingAhead + rest).take(MAX_SONGS)
        songs.clear()
        songs.addAll(ordered)
        Log.i(PREFETCH_TAG, "library lane: ${ordered.size} songs for Sidify (${missingAhead.size} not carried by the sources ahead)")
        start(context)
    }

    /** The external sources in front of Sidify, or null when Sidify serves no song or Direct comes first. */
    private fun sourcesAhead(context: Context, tier: String): List<String>? {
        val rows = PluginRoutes.sourceRows(context, tier)
        val ahead = rows.takeWhile { it.providerId != SpotifyAccountPool.SIDIFY_ID }
        if (ahead.size == rows.size || ahead.any { it.providerId == ProviderDefaults.DIRECT_ID }) return null
        return ahead.filterNot { it.isOrpheon }.map { it.providerId }
    }

    private fun start(context: Context) {
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                run(context)
            } catch (_: InterruptedException) {
            } catch (error: Throwable) {
                Log.i(PREFETCH_TAG, "library lane stopped: ${error.javaClass.simpleName} ${error.message}")
            } finally {
                running.set(false)
            }
        }, "spotishit-library-lane").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    private fun run(context: Context) {
        val generation = queue.generation
        while (true) {
            if (generation != queue.generation || !PrefetchPlan.enabled(context)) return
            val net = BackgroundBudget.conditions(context)
            if (!PrefetchPlan.allowsLibraryPass(net) || NetworkNotice.isPoorOrOffline(context)) return
            val wait = SpotifyAccountPool.libraryWaitMs(context, SpotifyAccountPool.SIDIFY_ID)
            if (wait < 0L) return
            if (wait > 0L) {
                Thread.sleep(minOf(wait, 30_000L))
                continue
            }
            // Songs the listener is about to hear come first; the lane only uses quiet moments.
            if (queue.hasNearSongs()) {
                Thread.sleep(5_000L)
                continue
            }
            listener.waitForInteractive()
            val song = songs.pollFirst() ?: return
            if (copies.playsWithoutSource(context, song) || isReady(context, song)) continue
            val route = routeFor(context, song) ?: continue
            copies.copy(context, PrefetchJob(song, Tier.LIBRARY, wholeSong = true, batch = 0L, index = 0), route, WHOLE_SONG)
        }
    }

    /**
     * True when the playback cache already holds a copy of [song] that a tap starts from at once:
     * enough of it from an extension ahead of Sidify in the order, or the whole song from Sidify.
     * Such a song needs no licence from the library lane; before this check the lane spent its
     * hourly allowance on the same leading songs again after every library pass.
     */
    private fun isReady(context: Context, song: SongsModel): Boolean {
        val trackId = song.spotifyTrackId
        val tier = PluginRoutes.playbackTier(context)
        val keys = runCatching { PlaybackCache.cache(context).keys }.getOrDefault(emptySet())
        if (keys.isEmpty()) return false
        for (row in PluginRoutes.sourceRows(context, tier)) {
            val providerId = row.providerId
            if (providerId == ProviderDefaults.DIRECT_ID || row.isOrpheon) continue
            val sidify = providerId == SpotifyAccountPool.SIDIFY_ID
            val ready = PlaybackCache.cachedExtensionAsset(
                keys = { keys },
                keyPrefix = PlaybackCache.extensionKey(providerId, tier, "spotify:track:$trackId", ""),
                preferredAsset = PlaybackCache.externalAssetKey(providerId, tier, trackId),
            ) { key ->
                if (sidify) PlaybackCache.isFullyCached(context, key)
                else PlaybackCache.hasInstantStart(context, key)
            } != null
            if (ready) return true
            if (sidify) return false
        }
        return false
    }

    /** Sidify's route for [song], or null when another source serves it. */
    private fun routeFor(context: Context, song: SongsModel): PrefetchRoute.External? {
        if (PluginRoutes.pinFor(context, song) != PluginRoutes.Pin.None) return null
        val tier = PluginRoutes.playbackTier(context)
        val track = PluginRoutes.descriptor(song, tier, pinned = false)
        val excluded = PluginRoutes.unplayableExclusions(song) + PluginRoutes.switchedOffFor(context, song)
        val host = PluginRoutes.host() ?: return null
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) return null
            if (row.isOrpheon) {
                // A lossless copy that is already checked plays first; Sidify is not needed.
                if (OrpheonRuntime.streamProvider(row.providerId)?.hasCachedStream(track) == true) return null
                continue
            }
            if (row.providerId != SpotifyAccountPool.SIDIFY_ID) continue
            if (host.dispatcher.isKnownUnavailable(row.providerId, track)) return null
            if (host.dispatcher.rateLimitRemainingMs(row.providerId) > 0L) return null
            if (!BackgroundBudget.mayStartExternalForPrefetch(context) &&
                !host.bindingManager.isBound(row.providerId)
            ) return null
            return PrefetchRoute.External(row.providerId, tier, track, PrefetchRoute.streamsOf(row.providerId, null))
        }
        return null
    }

    private companion object {
        const val MAX_SONGS = 400
    }
}
