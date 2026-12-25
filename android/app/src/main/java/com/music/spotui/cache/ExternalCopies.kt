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
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.TrackIdentityCheck
import kotlinx.coroutines.runBlocking

/**
 * Copies seekable streams of extensions outside the script engine to the playback cache, so
 * playback can use the local bytes.
 */
internal class ExternalCopies(
    private val listener: ListenerTurn,
    private val writes: CacheWrites,
    private val drive: DriveAhead,
) {
    /**
     * Copies the first [requestedBytes] of the song of [job], or [WHOLE_SONG]. Returns false only
     * when the extension could not serve the song, so the caller may try the next source.
     */
    fun copy(context: Context, job: PrefetchJob, route: PrefetchRoute.External, requestedBytes: Long): Boolean {
        val host = PluginRoutes.host() ?: return true
        // Sidify decrypts the whole track for its licence and serves it from a local file, so
        // the whole song is copied; a shorter copy would spend a licence on an intro.
        if (requestedBytes <= 0L || route.providerId == SpotifyAccountPool.SIDIFY_ID) {
            return copy(host, context, job, route, WHOLE_SONG)
        }
        return host.dispatcher.readingOpening(route.providerId, route.track).use {
            copy(host, context, job, route, requestedBytes)
        }
    }

    private fun copy(host: PluginHost, context: Context, job: PrefetchJob, route: PrefetchRoute.External, wantedBytes: Long): Boolean {
        if (holdsAnyCopy(context, job, route, wantedBytes)) return true
        // While a tapped song starts, background lookups wait. The tapped song itself is left to
        // playback: a second lookup of it would race the tap's own request to the same provider
        // and, for Sidify, spend the account's licence the tap needs.
        if (SongPlayer.awaitingStart) {
            if (listener.isCurrent(job)) job.log("left to playback")
            return true
        }
        if (drive.keep(context, job, route, wantedBytes)) return true
        val pinned = PluginRoutes.pinFor(context, job.song) != PluginRoutes.Pin.None
        if (cannotServeNow(host, route, pinned)) return false
        val answer = resolve(host, context, job, route, openingOnly = wantedBytes > 0L) ?: return false
        val stream = answer.streamResult ?: return true
        if (!pinned && isOtherRecording(job, route, answer)) {
            stream.closeFiles()
            host.dispatcher.reportWrongTrack(route.providerId, route.track)
            job.log("mismatched stream")
            return false
        }
        copyStream(host, context, job, route, answer.streamTier ?: route.tier, stream, wantedBytes)
        return true
    }

    /** Whether the cache holds the wanted bytes from this source already, whatever stream they came from. */
    private fun holdsAnyCopy(context: Context, job: PrefetchJob, route: PrefetchRoute.External, wantedBytes: Long): Boolean =
        PlaybackCache.cachedExtensionAsset(
            keys = { runCatching { PlaybackCache.cache(context).keys }.getOrDefault(emptySet()) },
            keyPrefix = PlaybackCache.extensionKey(route.providerId, route.tier, "spotify:track:${job.trackId}", ""),
            preferredAsset = PlaybackCache.externalAssetKey(route.providerId, route.tier, job.trackId),
        ) { key -> writes.isCached(context, key, wantedBytes) } != null

    /** Whether something the source answered since the route was chosen makes asking it again useless. */
    private fun cannotServeNow(host: PluginHost, route: PrefetchRoute.External, pinned: Boolean): Boolean {
        // The route was chosen before this job waited in the queue; a rate limit reported in the
        // meantime by another request also holds this one back.
        if (host.dispatcher.rateLimitRemainingMs(route.providerId) > 0L) return true
        // The same song is often queued from several tiers at once. A provider that failed it
        // while this job waited is not asked again; the caller moves on to the next source.
        return !pinned && host.dispatcher.isKnownUnavailable(route.providerId, route.track)
    }

    /** Asks the source for the song, or gives null when it does not have it or no account may ask. */
    private fun resolve(
        host: PluginHost, context: Context, job: PrefetchJob, route: PrefetchRoute.External, openingOnly: Boolean,
    ): ResolvedPlayback? {
        // Speculative work for an extension that requests a licence per track takes one slot
        // of an account's budget and runs on that account.
        val speculativeLicence = route.providerId == SpotifyAccountPool.SIDIFY_ID && job.tier != Tier.NEXT
        if (speculativeLicence &&
            !SpotifyAccountPool.reservePrefetch(context, route.providerId, library = job.tier == Tier.LIBRARY)
        ) return null
        val resolved = try {
            runBlocking {
                host.dispatcher.resolvePlayback(
                    track = route.track,
                    interactiveTap = false,
                    pinnedProviderId = route.providerId,
                    enrichIdentity = false,
                    openingOnly = openingOnly,
                    nextCopy = job.tier == Tier.NEXT,
                    cachedStream = { _, _ -> null },
                )
            }
        } finally {
            if (speculativeLicence) SpotifyAccountPool.releasePrefetch(route.providerId)
        }
        if (resolved is PluginHostResult.Success) return resolved.value
        StreamKeeping.failed(route.streams, job.trackId)
        job.log("external-miss")
        return null
    }

    /** Whether the length of the stream shows that it is another recording than the song of [job]. */
    private fun isOtherRecording(job: PrefetchJob, route: PrefetchRoute.External, answer: ResolvedPlayback): Boolean =
        TrackIdentityCheck.lengthMismatch(
            job.song.durationMs.toLong(),
            answer.matchResult?.matchedDurationMs ?: 0L,
            PluginRoutes.isCatalogSource(route.providerId),
        )

    /** Copies [stream], which the source gave in the quality [tier], and closes its files. */
    private fun copyStream(
        host: PluginHost, context: Context, job: PrefetchJob, route: PrefetchRoute.External, tier: String,
        stream: StreamResult, wantedBytes: Long,
    ) {
        val pipe = stream.transportType == PluginContract.TransportType.PIPE_FD
        if (pipe || !stream.seekable || stream.isSegmented) {
            stream.closeFiles()
            StreamKeeping.notKept(route.streams, job.trackId, pipe)
            job.log("stream cannot be kept")
            return
        }
        StreamKeeping.kept(route.streams)
        val asset = assetOf(stream, route.providerId, tier, job.trackId) ?: return stream.closeFiles()
        val key = PlaybackCache.extensionKey(route.providerId, tier, "spotify:track:${job.trackId}", asset)
        val target = CacheTarget(key, stream.lengthNow(), wantedBytes)
        if (!writes.accepts(context, job, target, stream.audio)) return stream.closeFiles()
        val bridged = host.streamBridge.bridge(
            pluginId = route.providerId,
            streamResult = stream,
            title = job.song.title,
            artist = job.song.singer,
            coverUri = job.song.coverUri,
            album = job.song.album,
        ) as? PluginHostResult.Success ?: return stream.closeFiles()
        // From here on the media source owns the files of the stream.
        val mediaSource = bridged.value
        try {
            val uri = mediaSource.mediaItem.localConfiguration?.uri ?: return
            val upstream = mediaSource.dataSourceFactory.createDataSource()
            writes.write(context, job, target, uri, upstream, sourceName = route.providerId)
        } finally {
            runCatching { mediaSource.close() }
        }
    }

    /** The name of the audio within the source, or null for a stream that cannot be read from a file or address. */
    private fun assetOf(stream: StreamResult, providerId: String, tier: String, trackId: String): String? {
        val named = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
        return when (stream.transportType) {
            PluginContract.TransportType.URL -> named ?: stream.streamUrl?.takeIf { it.isNotBlank() }
            PluginContract.TransportType.SEEKABLE_FD -> named ?: PlaybackCache.externalAssetKey(providerId, tier, trackId)
            else -> null
        }
    }

    private val StreamResult.isSegmented: Boolean
        get() = transportType == PluginContract.TransportType.URL &&
            PluginStreamBridge.isSegmentedStream(streamUrl, audio?.mimeType)

    /** The length of the stream: the one it states, or that of its file unless the file still grows; -1 when unknown. */
    private fun StreamResult.lengthNow(): Long {
        val stated = audio?.contentLengthBytes ?: -1L
        if (stated > 0L) return stated
        val growing = extras.getBoolean(PluginStreamBridge.EXTRA_PROGRESSIVE_FD, false)
        if (transportType != PluginContract.TransportType.SEEKABLE_FD || growing) return -1L
        return runCatching { streamFd?.statSize ?: -1L }.getOrDefault(-1L)
    }

    private fun StreamResult.closeFiles() {
        runCatching { streamFd?.close() }
        runCatching { introPrefixFd?.close() }
    }
}
