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

package com.music.spotui.browser

import android.app.Application
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Entry points for the in-app browser and its page bridge. */
object SpotUiFeature {
    /** Installs the process-wide browser services. Must run before binding a host. */
    @JvmStatic
    fun initialize(application: Application) {
        SpotUiAppGraph.install(application)
    }

    /**
     * Attaches [host] as the browser surface shown by the app.
     *
     * @throws IllegalStateException when [initialize] has not run
     */
    @JvmStatic
    fun bindBrowserHost(host: SpotUiBrowserHost) {
        val graph = SpotUiAppGraph.current()
            ?: error("SpotUiFeature.initialize must run first")
        graph.bindBrowserHost(host)
    }

    /** Detaches [host], leaving the browser surface unavailable. */
    @JvmStatic
    fun unbindBrowserHost(host: SpotUiBrowserHost) {
        SpotUiAppGraph.current()?.unbindBrowserHost(host)
    }

    /** Returns the attached browser host, or null. */
    @JvmStatic
    fun browserHost(): SpotUiBrowserHost? = SpotUiAppGraph.current()?.browserHost()

    /** Passes a page event to the bridge runtime and returns whether it decoded. */
    @JvmStatic
    fun onSpotifyPluginEvent(encodedEvent: String): Boolean =
        SpotifyPluginRuntime.onNativeEvent(encodedEvent)

    /** Current page-bridge connection state. */
    @JvmStatic
    fun pluginConnection(): StateFlow<SpotifyPluginConnectionState> =
        SpotifyPluginRuntime.connection

    /** Events reported by the page bridge. */
    @JvmStatic
    fun pluginEvents(): SharedFlow<SpotifyPluginEvent> = SpotifyPluginRuntime.events
}
