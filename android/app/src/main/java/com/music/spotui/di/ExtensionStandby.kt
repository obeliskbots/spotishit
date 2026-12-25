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
import androidx.media3.datasource.PlaceholderDataSource
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.di.SongPlayer.NativePlaybackIdentity
import com.music.spotui.di.SongPlayer.PluginStandby
import com.music.spotui.di.SongPlayer.StandbyResolution
import com.music.spotui.library.ServerLibrary
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.net.DataMode
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Finds the extension that will play the next song and prepares its stream, so that the song starts
 * without a gap or blends in. [streams] reads the stream; [newIdentity] names the item that the
 * player will hold for a query and song.
 *
 * Runs on a worker of [CrossfadeStart], because it waits for the extension.
 */
internal class ExtensionStandby(
    private val streams: ExtensionStreams,
    private val newIdentity: (query: String, songId: Int?) -> NativePlaybackIdentity,
) {
    /** Resolves extension playback for the next queue row and reports a NoteBurner miss to the caller. */
    fun resolve(context: Context, song: SongsModel, query: String): StandbyResolution {
        val noStandby = StandbyResolution(null)
        val appContext = context.applicationContext
        if (NetworkNotice.isOffline(appContext) || query.startsWith("episode:") ||
            RadioDirectory.isRadio(query) ||
            FreeAudiobooks.isChapter(query) ||
            ServerLibrary.isServer(query) ||
            PlaylistFiles.needsOwnCopy(query)
        ) return noStandby
        val host = PluginRoutes.host() ?: return noStandby
        val pin = PluginRoutes.pinFor(appContext, song)
        if (pin is PluginRoutes.Pin.Unrouted) return noStandby
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        if (pinnedId == ProviderDefaults.DIRECT_ID) return noStandby
        val tier = PluginRoutes.playbackTier(appContext)
        val unavailable = PluginRoutes.switchedOffFor(appContext, song) + PluginRoutes.unplayableExclusions(song)
        val rows = PluginRoutes.sourceRows(appContext, tier)
        val afterDirect = if (pinnedId == null) {
            val before = PluginRoutes.beforeDirect(rows, unavailable).mapTo(hashSetOf()) { it.providerId }
            rows.map { it.providerId }.filterNot { it in before }
        } else {
            emptyList()
        }
        val track = PluginRoutes.descriptor(song, tier, pinned = pinnedId != null)
        val ruledOut = unavailable + ProviderDefaults.DIRECT_ID + afterDirect
        // A provider known not to have the track (a confirmed refusal, or a recent failure that
        // was not a network problem, timeout or rate limit) is left out, so the standby does not
        // start that extension's process again only to be refused. A pinned song keeps its pin.
        val knownMissing = if (pinnedId == null) {
            rows.map { it.providerId }.filter { it !in ruledOut && host.dispatcher.isKnownUnavailable(it, track) }
        } else {
            emptyList()
        }
        val excluded = ruledOut + knownMissing
        val noteBurner = ProviderDefaults.NOTEBURNER_ID
        val noteBurnerAheadOfDirect = pinnedId == null && PluginRoutes.noteBurnerBeforeDirect(rows, unavailable)
        var noteBurnerFailed = noteBurnerAheadOfDirect && host.dispatcher.isKnownUnavailable(noteBurner, track)
        fun recordFailure(result: PluginHostResult<ResolvedPlayback>?) {
            val failure = (result as? PluginHostResult.Failure)?.error as? PluginHostError.AllProvidersFailed ?: return
            if (noteBurnerAheadOfDirect && failure.attempts.any {
                    it.providerId == noteBurner && it.error !is PluginHostError.Cancelled
                }
            ) noteBurnerFailed = true
        }
        // With Data saver on, a whole copy of any quality on the phone serves the song, as it does on a tap.
        val whole = if (DataMode.saverNow(appContext)) runCatching {
            runBlocking(Dispatchers.IO) {
                streams.findCompleteCachedStream(appContext, query, song, tier, pinnedId, unavailable + ProviderDefaults.DIRECT_ID)
            }
        }.getOrNull() else null
        if (whole != null) {
            prepare(appContext, song, query, tier, whole)?.let { return StandbyResolution(it) }
        }
        val resolved = runCatching {
            runBlocking(Dispatchers.IO) {
                streams.driveStream(appContext, host, song, track, pinnedId, excluded) ?: host.dispatcher.resolvePlayback(
                    track = track,
                    interactiveTap = false,
                    pinnedProviderId = pinnedId,
                    excludedProviderIds = excluded,
                    enrichIdentity = false,
                    // The standby is the song that plays next, so it is not spaced like prefetch, and
                    // a closed extension that is asked starts now: the song needs it in any case.
                    upNext = true,
                    cachedStream = { providerId, descriptor ->
                        streams.recentPluginStream(appContext, query, providerId, descriptor.preferredQuality)
                    },
                )
            }
        }.getOrNull()
        recordFailure(resolved)
        val playback = (resolved as? PluginHostResult.Success)?.value
            ?: runBlocking(Dispatchers.IO) { streams.driveCopyInstead(appContext, track) }?.value
            ?: return StandbyResolution(null, noteBurnerFailed)
        val standby = prepare(appContext, song, query, tier, playback)
        return StandbyResolution(standby, standby == null && (noteBurnerFailed ||
            (noteBurnerAheadOfDirect && playback.providerId == noteBurner)))
    }

    private fun prepare(
        appContext: Context, song: SongsModel, query: String, tier: String, value: ResolvedPlayback,
        identity: NativePlaybackIdentity = newIdentity(query, song.id),
    ): PluginStandby? {
        val host = PluginRoutes.host() ?: return null
        val stream = value.streamResult ?: return null
        if (value.claimed) return null
        val supportedTransport = stream.transportType == PluginContract.TransportType.URL ||
            stream.transportType == PluginContract.TransportType.PIPE_FD ||
            stream.transportType == PluginContract.TransportType.SEEKABLE_FD
        if (!supportedTransport) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return null
        }
        val bridged = host.streamBridge.bridge(
            pluginId = value.providerId,
            streamResult = stream,
            title = song.title,
            artist = song.singer,
            coverUri = song.coverUri,
            album = song.album,
        ) as? PluginHostResult.Success ?: return null

        val source = bridged.value
        val item = source.mediaItem.buildUpon().setMediaId(identity.token.toString())
        val resolvedTier = value.streamTier ?: tier
        val upstream = streams.pluginUpstream(appContext, query, song, value.providerId, resolvedTier, stream, source)
        val key = streams.pluginMediaKey(query, value.providerId, resolvedTier, stream, song)
            ?.takeIf { isSpotifyPlaybackCacheEnabled(appContext) }
            ?.takeIf { streams.preparePluginCacheKey(appContext, it, stream) }
        val factory = if (key == null) {
            streams.losslessTap(appContext, upstream, stream, source, value.providerId, resolvedTier, query, song)
        } else {
            item.setCustomCacheKey(key)
            streams.keepForReplay(appContext, key, query, song, value.providerId, resolvedTier, stream, source)
            streams.pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = streams.pluginMediaSource(stream, mediaItem, factory)
        val qualityLabel = stream.audio?.qualityLabel?.takeIf { it.isNotBlank() } ?: ""
        return PluginStandby(
            providerId = value.providerId,
            providerDisplayName = value.providerDisplayName,
            qualityLabel = qualityLabel,
            cacheKey = key,
            mediaSource = media,
            streamSource = source,
        ).let { standby ->
            // The standby holds its cache key until it is closed or promoted (see CrossfadeStart).
            // When the cached copy under the key is being removed, no standby is prepared; the
            // song then starts through its own route when it is reached.
            // A standby that plays from the cached copy alone checks it again once the hold is
            // taken, because the copy may have been removed after it was found complete.
            if (PlaybackCache.hold(standby, key) &&
                (upstream !== PlaceholderDataSource.FACTORY || ExtensionStreams.playsFromCacheAlone(appContext, key, held = true))
            ) {
                standby
            } else {
                PlaybackCache.drop(standby)
                source.close()
                null
            }
        }
    }
}
