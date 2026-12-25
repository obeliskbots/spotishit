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
package com.music.spotui.youtube

import android.content.Context
import android.util.Log
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.stream.DirectDeviceVerdict
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Adds [YouTubeProvider] to the plugin host while the YouTube extension is not installed. An
 * installed extension takes its place, also while the listener has it switched off.
 *
 * It takes part in the order of the sources only on a phone that would have no source without it,
 * because the license service has declined Direct there ([DirectDeviceVerdict.declined]). On every
 * other phone it serves just the songs that the listener added from YouTube Music
 * ([com.music.spotui.additions.EngineSongs]).
 */
internal object BuiltInYouTube {
    private const val TAG = "SpotishitYouTube"

    /** Keeps the source up to date with the verdict on Direct and with the installed extensions. */
    fun install(context: Context, catalog: PluginCatalog, registry: ProviderRegistry, scope: CoroutineScope) {
        val app = context.applicationContext
        val provider = YouTubeProvider(app)
        val update = { update(app, catalog, registry, provider) }
        update()
        // Called on the thread that reports the refusal, so the source is there before the song
        // that was refused is offered to the next source.
        DirectDeviceVerdict.onChange = update
        scope.launch { catalog.plugins.collect { update() } }
    }

    @Synchronized
    private fun update(context: Context, catalog: PluginCatalog, registry: ProviderRegistry, provider: YouTubeProvider) {
        val needed = catalog.findById(provider.providerId) == null
        provider.pinnedOnly = !DirectDeviceVerdict.declined(context)
        val added = registry.listBuiltInProviders().any { it === provider }
        if (needed == added) return
        if (needed) registry.registerBuiltInProvider(provider) else registry.unregisterBuiltInProvider(provider.providerId)
        Log.i(TAG, if (needed) "built-in YouTube source added" else "built-in YouTube source removed")
    }
}
