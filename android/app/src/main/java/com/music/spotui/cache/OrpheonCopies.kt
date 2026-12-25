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
import android.net.Uri
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.media.HeaderInjectingHttpDataSourceFactory
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.stream.PluginRoutes
import kotlinx.coroutines.runBlocking

/** Copies songs of the extensions that run in the app's own script engine to the playback cache. */
internal class OrpheonCopies(
    private val listener: ListenerTurn,
    private val writes: CacheWrites,
    private val drive: DriveAhead,
) {
    /** Copies the first [wantedBytes] of the song of [job], or [WHOLE_SONG], unless the cache holds them. */
    fun copy(context: Context, job: PrefetchJob, route: PrefetchRoute.Orpheon, wantedBytes: Long) {
        fun keyOf(asset: String) =
            PlaybackCache.extensionKey(route.providerId, route.tier, "spotify:track:${job.trackId}", asset)

        if (writes.isCached(context, keyOf(route.provider.assetKey(route.track)), wantedBytes)) return
        if (listener.startsAnother(job)) return
        if (drive.keep(context, job, route, wantedBytes)) return
        val stream = runBlocking { route.provider.warmStream(route.track, lowPriority = job.isSpeculative) } ?: run {
            job.log("no verified stream")
            return
        }
        PluginRoutes.host()?.dispatcher?.noteNeeded(route.providerId, route.tier)
        if (stream.transportType != PluginContract.TransportType.URL) return
        val url = stream.streamUrl?.takeIf { it.isNotBlank() } ?: return
        // Playlists and manifests are read as many files and are not cached ahead as one file.
        if (PluginStreamBridge.isSegmentedStream(url, stream.audio?.mimeType)) {
            job.log("segmented stream")
            return
        }
        val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() } ?: url
        val target = CacheTarget(keyOf(asset), stream.audio?.contentLengthBytes ?: -1L, wantedBytes)
        if (!writes.accepts(context, job, target, stream.audio)) return
        val upstream = HeaderInjectingHttpDataSourceFactory(stream.headers, DeferredStreamDataSource.USER_AGENT).createDataSource()
        writes.write(context, job, target, Uri.parse(url), upstream, sourceName = null)
    }
}
