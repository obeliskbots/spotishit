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

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

/** Encodes commands and decodes events for the page-side Spotify bridge. */
object SpotifyPluginCodec {
    private const val MAX_REQUEST_ID_LENGTH = 128

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    /**
     * Encodes [command] after checking its protocol version, request ID and
     * seek position.
     *
     * @throws IllegalArgumentException when the command is not valid
     */
    fun encode(command: SpotifyPluginCommand): String {
        require(command.protocolVersion == SpotifyPluginCommand.PROTOCOL_VERSION) {
            "Unsupported Spotify plugin protocol version"
        }
        require(command.requestId.length in 1..MAX_REQUEST_ID_LENGTH) {
            "Invalid Spotify plugin request ID"
        }
        require(command !is SpotifyPluginCommand.Seek || command.positionMs >= 0) {
            "Seek position cannot be negative"
        }
        val encoded = json.encodeToString(SpotifyPluginCommand.serializer(), command)
        requireBounded(encoded)
        return encoded
    }

    /**
     * Decodes an event from the page.
     *
     * @throws IllegalArgumentException when the message is too large or uses
     * another protocol version
     * @throws kotlinx.serialization.SerializationException when the message is
     * not a valid event
     */
    fun decodeEvent(value: String): SpotifyPluginEvent {
        requireBounded(value)
        val event = json.decodeFromString(SpotifyPluginEvent.serializer(), value)
        require(event.protocolVersion == SpotifyPluginCommand.PROTOCOL_VERSION) {
            "Unsupported Spotify plugin protocol version"
        }
        return event
    }

    private fun requireBounded(value: String) {
        require(value.encodeToByteArray().size <= SpotifyPluginCommand.MAX_MESSAGE_BYTES) {
            "Spotify plugin message exceeds the size limit"
        }
    }
}
