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
package com.music.spotui.plugin.host.dangerous

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.dangerous.DangerousWebPlaybackEngine
import com.music.spotui.plugin.api.dangerous.WebPlaybackCoordinator
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry

/** Registers an attached dangerous web engine as the plugin's ordered built-in playback provider. */
class DangerousWebPlaybackCoordinator(
    private val delegate: WebPlaybackCoordinator,
    private val catalog: PluginCatalog,
    private val registry: ProviderRegistry,
) : WebPlaybackCoordinator {
    override fun registerWebPlaybackEngine(pluginId: String, engine: DangerousWebPlaybackEngine) {
        delegate.registerWebPlaybackEngine(pluginId, engine)
        val plugin = catalog.findById(pluginId) ?: return
        if (!plugin.requestsInProcessExecution ||
            plugin.capabilities and PluginContract.Capability.CAP_MEDIA_STREAM == 0
        ) return
        registry.registerBuiltInProvider(object : BuiltInProvider {
            override val providerId = pluginId
            override val displayName = plugin.displayName
            override val capabilities = setOf(ProviderCapability.STREAM)
            override val defaultPriority = plugin.defaultPriority

            override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim>? {
                if (!engine.canAcceptPlaybackRequest()) return null
                return if (engine.playTrack(
                        track,
                        0L,
                        track.extras.getString(PluginContract.ExtraKeys.CONTEXT_URI),
                    )) {
                    PluginHostResult.Success(PlaybackClaim(providerId))
                } else {
                    null
                }
            }
        })
    }

    override fun unregisterWebPlaybackEngine(pluginId: String) {
        delegate.unregisterWebPlaybackEngine(pluginId)
        registry.unregisterBuiltInProvider(pluginId)
    }

    override fun reportWebPlaybackState(snapshot: PlaybackSnapshot) = delegate.reportWebPlaybackState(snapshot)
    override fun reportWebPlaybackUnavailable(spotishitTrackId: String, reason: String) =
        delegate.reportWebPlaybackUnavailable(spotishitTrackId, reason)
    override fun lookupTrackIdForUri(spotishitTrackId: String) = delegate.lookupTrackIdForUri(spotishitTrackId)
}
