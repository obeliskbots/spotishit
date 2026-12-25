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
package com.music.spotui.drive

import android.content.Context
import android.net.ConnectivityManager
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.stream.PluginRoutes

/**
 * Chooses a copy in Google Drive for a song that starts, so that no source has to be asked for it.
 *
 * A copy that the listener put there, and one as good as the quality asked for, play before every
 * source ([DriveCopy.playsFirst]). Another one, for example of a song that was played while the first
 * source had a fault, is used only when none of the sources before its own has the song.
 *
 * The song plays from any copy, whatever its source and quality, when the source that should play it
 * does not ([instead]).
 */
internal object DrivePlayback {
    /** How many times the bit rate asked for a copy may have on a metered network. */
    private const val METERED_FACTOR = 2

    /**
     * The song [track] from Drive, or null when Drive has no copy to play. A whole copy that the
     * phone holds itself, which [cached] gives, needs no connection and comes first. After a source
     * has [failed] at the song a copy that the listener put into Drive plays at once.
     */
    suspend fun resolve(
        context: Context,
        host: PluginHost,
        track: TrackDescriptor,
        pinnedProviderId: String?,
        excluded: Set<String>,
        failed: Boolean,
        cached: (provider: String, whole: Boolean) -> StreamResult?,
    ): ResolvedPlayback? {
        val tier = track.preferredQuality
        if (pinnedProviderId != null && host.dispatcher.hasNothingNow(pinnedProviderId, track)) {
            host.dispatcher.resolveCachedPlayback(track, pinnedProviderId, excluded) { provider, _ -> cached(provider, true) }
                ?.let { return it }
            instead(context, track)?.let { return it }
        }
        if (failed && pinnedProviderId == null) instead(context, track, chosenOnly = true)?.let { return it }
        val copies = copies(context, host, track, pinnedProviderId, excluded).filter { DriveStreams.playable(context, it) }
        val first = copies.firstOrNull() ?: return null
        host.dispatcher.resolveCachedPlayback(track, pinnedProviderId, excluded) { provider, _ ->
            cached(provider, true)?.takeIf { asGoodAs(first, it) }
        }?.let { return it }
        if (first.playsFirst(tier)) return playback(context, first)
        val order = PluginRoutes.sourceRows(context, tier).map { it.providerId }
        fun missingBefore(provider: String) = order.takeWhile { it != provider }
            .all { it in excluded || host.dispatcher.hasNothingNow(it, track) }
        var chosen: DriveCopy? = null
        return host.dispatcher.resolveCachedPlayback(track, pinnedProviderId, excluded) { provider, _ ->
            cached(provider, false) ?: copies.firstOrNull { it.name.provider == provider && missingBefore(provider) }
                ?.let { copy -> DriveStreams.stream(context, copy).also { chosen = copy } }
        }?.let { found ->
            // The bytes are kept under the quality the copy was once asked for.
            found.copy(streamTier = chosen?.name?.tier ?: found.streamTier)
        }
    }

    /**
     * The song [track] from Drive for a source that does not play it: the best copy, whatever its source
     * and quality, or null when Drive has none to play. With [chosenOnly] only those count that the
     * listener put there.
     */
    fun instead(context: Context, track: TrackDescriptor, chosenOnly: Boolean = false): ResolvedPlayback? {
        val held = DriveCopies.of(context, track.spotifyTrackId.orEmpty()).filter { it.chosen || !chosenOnly }
        if (held.isEmpty()) return null
        return ordered(held, track.preferredQuality, metered = false) { true }
            .firstOrNull { DriveStreams.playable(context, it) }?.let { playback(context, it) }
    }

    /** The copy of [song] that will play before every source, or null, so that it can be prepared. */
    fun ahead(context: Context, song: SongsModel): DriveCopy? {
        if (DriveCopies.of(context, song.spotifyTrackId).isEmpty()) return null
        val host = PluginRoutes.host() ?: return null
        val pin = PluginRoutes.pinFor(context, song)
        if (pin is PluginRoutes.Pin.Unrouted) return null
        val pinned = (pin as? PluginRoutes.Pin.Host)?.providerId
        val excluded = PluginRoutes.unplayableExclusions(song) +
            if (pinned != null) emptySet() else PluginRoutes.switchedOffFor(context, song)
        val track = PluginRoutes.descriptor(song, PluginRoutes.playbackTier(context), pinned = pinned != null)
        return copies(context, host, track, pinned, excluded).firstOrNull { DriveStreams.playable(context, it) }
            ?.takeIf { it.playsFirst(track.preferredQuality) }
    }

    /** The copies that may play as [track], the one to play first in front. */
    private fun copies(
        context: Context, host: PluginHost, track: TrackDescriptor, pinned: String?, excluded: Set<String>,
    ): List<DriveCopy> {
        val held = DriveCopies.of(context, track.spotifyTrackId.orEmpty())
        if (held.isEmpty()) return held
        return ordered(held, track.preferredQuality, metered(context)) { PlaybackCache.isFullyCached(context, it.name.key) }.filter { copy ->
            val provider = copy.name.provider
            if (pinned != null) provider == pinned
            else provider !in excluded && !host.dispatcher.isWrongTrack(provider, track)
        }
    }

    /**
     * [copies] for the quality [tier], the best choice first. On a [metered] network those that take
     * far more data than was asked for are left out, unless the phone holds them in full ([onPhone]).
     */
    internal fun ordered(copies: List<DriveCopy>, tier: String, metered: Boolean, onPhone: (DriveCopy) -> Boolean): List<DriveCopy> {
        val most = tier.toLongOrNull()?.takeIf { metered }?.let { it * METERED_FACTOR } ?: Long.MAX_VALUE
        return copies.filter { it.kbps <= most || onPhone(it) }.sortedWith(
            compareByDescending<DriveCopy> { it.meets(tier) }
                .thenByDescending { it.chosen }
                .thenByDescending { it.name.tier == tier }
                .thenByDescending { it.bytes },
        )
    }

    /** Whether [cached], which the phone holds in full, need not give way to [copy] for its quality. */
    private fun asGoodAs(copy: DriveCopy, cached: StreamResult): Boolean {
        val bytes = cached.audio?.contentLengthBytes ?: 0L
        return bytes <= 0L || bytes >= copy.bytes * 3 / 4
    }

    private fun metered(context: Context): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false

    /** A copy of the song [trackId] that the phone holds in full, which plays without a connection. */
    fun offline(context: Context, trackId: String, excluded: Set<String>): ResolvedPlayback? =
        DriveCopies.of(context, trackId)
            .firstOrNull { it.name.provider !in excluded && PlaybackCache.isFullyCached(context, it.name.key) }
            ?.let { playback(context, it) }

    private fun playback(context: Context, copy: DriveCopy) = ResolvedPlayback(
        providerId = copy.name.provider,
        providerDisplayName = copy.source,
        isBuiltIn = false,
        matchResult = null,
        streamResult = DriveStreams.stream(context, copy),
        streamTier = copy.name.tier,
        fromPlaybackCache = true,
    )
}
