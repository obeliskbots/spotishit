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
package com.music.spotui.plugin.host.callback

import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.RemoteCommand
import com.music.spotui.plugin.api.v1.TrackDescriptor

/**
 * Host playback control delegate implemented by the Spotishit player core to handle
 * remote transport commands from approved `CAP_REMOTE_CONTROL` plugins.
 */
interface PlaybackControlDelegate {
    /** Executes a remote transport command and returns a [PluginError] (`ERROR_NONE` on success). */
    fun executeRemoteCommand(pluginId: String, command: RemoteCommand): PluginError

    /** Returns the current host [PlaybackSnapshot]. */
    fun getCurrentSnapshot(): PlaybackSnapshot
}

/**
 * Listener notified of asynchronous events pushed by plugins through `IHostCallback`.
 */
interface PluginCallbackListener {
    fun onStatusChanged(pluginId: String, status: PluginStatus) {}
    fun onSettingsChanged(pluginId: String) {}
    fun onErrorReported(pluginId: String, error: PluginError) {}
    /** Invalidates the provider's cached resolution and reloads the track if it is current. */
    fun onTrackOverrideChanged(pluginId: String, track: TrackDescriptor) {}
    fun onToastRequested(pluginId: String, message: String) {}
}
