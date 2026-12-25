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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes

/** Chooses the source of an instant-start copy (see [PredictiveCache]). */
internal object InstantRoute {

    /**
     * The external extension that would serve [song] when the in-process extension ahead of it
     * has nothing ready, or null. Only sources ahead of Direct are considered, matching the
     * dispatcher's instant start.
     */
    fun find(context: Context, song: SongsModel, work: Tier): PrefetchRoute.External? {
        if (!PluginRoutes.streamRouted()) return null
        val tier = PluginRoutes.playbackTier(context)
        if (PluginRoutes.pinFor(context, song) != PluginRoutes.Pin.None) return null
        val excluded = PluginRoutes.switchedOffFor(context, song) + PluginRoutes.unplayableExclusions(song)
        val track = PluginRoutes.descriptor(song, tier, pinned = false)
        val host = PluginRoutes.host() ?: return null
        var aheadUncached = false
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) return null
            if (row.isOrpheon) {
                val provider = OrpheonRuntime.streamProvider(row.providerId) ?: continue
                if (provider.isCatalogMiss(track) || provider.isPaused()) continue
                if (provider.hasCachedStream(track)) return null
                val key = PlaybackCache.extensionKey(
                    row.providerId, tier, "spotify:track:${song.spotifyTrackId}", provider.assetKey(track),
                )
                if (PlaybackCache.cachedPrefixBytes(context, key) >= PlaybackCache.INSTANT_START_BYTES) return null
                aheadUncached = true
                continue
            }
            // When the first source is external, the regular pass already caches it.
            if (!aheadUncached) return null
            if (host.catalog.findById(row.providerId) == null && !PluginRoutes.isAddedSource(row.providerId)) continue
            val streams = streamsToAsk(context, host, row.providerId, song.spotifyTrackId, work) ?: return null
            return PrefetchRoute.External(row.providerId, tier, track, streams)
        }
        return null
    }

    /**
     * The name of the streams of [providerId] (see [StreamKeeping]) when it can be asked for the
     * song [trackId] now, or null.
     */
    private fun streamsToAsk(context: Context, host: PluginHost, providerId: String, trackId: String, work: Tier): String? {
        if (host.dispatcher.rateLimitRemainingMs(providerId) > 0L) return null
        if (!SpotifyAccountPool.prefetchAllowed(context, providerId)) return null
        val extension = host.catalog.findById(providerId)
        if (extension != null && !BackgroundBudget.mayStartExternalForPrefetch(context) &&
            !host.bindingManager.isBound(extension.pluginId)
        ) return null
        val streams = PrefetchRoute.streamsOf(providerId, extension)
        if (!StreamKeeping.worthAsking(streams, trackId)) return null
        if (!ExtensionPacing.tryStart(providerId, PrefetchPlan.urgencyOf(work))) return null
        return streams
    }
}
