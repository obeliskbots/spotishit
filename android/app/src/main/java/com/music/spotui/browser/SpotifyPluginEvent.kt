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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A message reported by the page-side Spotify bridge.
 *
 * Ready messages announce the extension and page bridge, state messages carry
 * playback progress, and result and error messages complete a command.
 */
@Serializable
sealed interface SpotifyPluginEvent {
    /** Protocol version reported by the page. */
    val protocolVersion: Int

    /** The extension is installed and has announced itself. */
    @Serializable
    @SerialName("extension_ready")
    data class Ready(
        override val protocolVersion: Int,
        val extensionId: String,
    ) : SpotifyPluginEvent

    /** The page bridge can accept commands. */
    @Serializable
    @SerialName("bridge_ready")
    data class BridgeReady(
        override val protocolVersion: Int,
        val tabId: Int,
        val url: String,
    ) : SpotifyPluginEvent

    /** Current playback state of the page. */
    @Serializable
    @SerialName("player_state")
    data class State(
        override val protocolVersion: Int,
        val playing: Boolean,
        val title: String,
        val artist: String,
        val positionMs: Long,
        val durationMs: Long,
        val route: String,
        val tabId: Int = -1,
        val url: String = "",
    ) : SpotifyPluginEvent

    /** Playback reached the end of the page's queue. */
    @Serializable
    @SerialName("playback_ended")
    data class Ended(
        override val protocolVersion: Int,
        val tabId: Int = -1,
        val url: String = "",
    ) : SpotifyPluginEvent

    /** The managed tab was closed. */
    @Serializable
    @SerialName("managed_tab_closed")
    data class ManagedTabClosed(
        override val protocolVersion: Int,
    ) : SpotifyPluginEvent

    /** A command completed successfully or failed. */
    @Serializable
    @SerialName("command_result")
    data class CommandResult(
        override val protocolVersion: Int,
        val requestId: String,
        val command: String,
        val ok: Boolean,
        val detail: String,
    ) : SpotifyPluginEvent

    /** The page reported an error. */
    @Serializable
    @SerialName("error")
    data class Error(
        override val protocolVersion: Int,
        val code: String,
        val detail: String,
        val requestId: String = "",
    ) : SpotifyPluginEvent
}
