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

import com.music.spotui.orpheon.OrpheonProvider
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DirectPrefetch
import com.music.spotui.stream.PluginRoutes

/** The source a song is cached ahead from, the quality [tier] and the [track] it is asked for. */
internal sealed class PrefetchRoute(
    val providerId: String,
    val tier: String,
    val track: TrackDescriptor,
) {
    /** An extension that runs in the app's own script engine. */
    class Orpheon(
        val provider: OrpheonProvider,
        providerId: String,
        tier: String,
        track: TrackDescriptor,
    ) : PrefetchRoute(providerId, tier, track)

    /** Any other extension. [streams] names it and its version for [StreamKeeping]. */
    class External(
        providerId: String,
        tier: String,
        track: TrackDescriptor,
        val streams: String,
    ) : PrefetchRoute(providerId, tier, track)

    /** Direct, which caches through its own paced queue ([DirectPrefetch]). */
    class Direct(
        tier: String,
        track: TrackDescriptor,
    ) : PrefetchRoute(ProviderDefaults.DIRECT_ID, tier, track)

    companion object {
        /** The name under which [StreamKeeping] knows the source [providerId]: an updated extension starts anew. */
        fun streamsOf(providerId: String, extension: DiscoveredPlugin?): String =
            "$providerId/${extension?.versionCode ?: 0L}"
    }
}

/** True for an extension that runs in the app's own script engine. */
internal val PluginRoutes.SourceRow.isOrpheon: Boolean get() = providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)
