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
 * A command sent to the page-side Spotify bridge.
 *
 * Commands carry a caller-supplied request identifier and the protocol
 * version. The bridge reports completion with [SpotifyPluginEvent.CommandResult].
 */
@Serializable
sealed interface SpotifyPluginCommand {
    /** Protocol version understood by both sides. */
    val protocolVersion: Int

    /** Identifier that correlates a command with its result. */
    val requestId: String

    /** Asks the page for its current playback state. */
    @Serializable
    @SerialName("poll")
    data class Poll(
        override val requestId: String,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    /** Starts playback in the page. */
    @Serializable
    @SerialName("play")
    data class Play(
        override val requestId: String,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    /** Pauses playback in the page. */
    @Serializable
    @SerialName("pause")
    data class Pause(
        override val requestId: String,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    /** Moves playback to [positionMs]. */
    @Serializable
    @SerialName("seek")
    data class Seek(
        override val requestId: String,
        val positionMs: Long,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    /** Skips to the next item. */
    @Serializable
    @SerialName("next")
    data class Next(
        override val requestId: String,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    /** Returns to the previous item. */
    @Serializable
    @SerialName("previous")
    data class Previous(
        override val requestId: String,
        override val protocolVersion: Int = PROTOCOL_VERSION,
    ) : SpotifyPluginCommand

    companion object {
        /** Current bridge protocol version. */
        const val PROTOCOL_VERSION = 1

        /** Largest accepted JSON message. */
        const val MAX_MESSAGE_BYTES = 65536

        /** Identifier of the page extension that hosts the bridge. */
        const val EXTENSION_ID = "dejggghbgponkkcbcddmjnlikefggbdj"

        /** Native messaging host name used by the page bridge. */
        const val NATIVE_HOST = "com.music.spotui.spotify_bridge"
    }
}
