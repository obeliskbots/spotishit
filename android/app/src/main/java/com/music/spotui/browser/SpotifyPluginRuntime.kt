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

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Holds the page-bridge connection state and recent bridge events. */
object SpotifyPluginRuntime {
    private val mutableConnection =
        MutableStateFlow(SpotifyPluginConnectionState.DISCONNECTED)
    private val mutableEvents = MutableSharedFlow<SpotifyPluginEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Current connection state. */
    val connection: StateFlow<SpotifyPluginConnectionState> = mutableConnection.asStateFlow()

    /** Events reported by the page, with the oldest dropped when full. */
    val events: SharedFlow<SpotifyPluginEvent> = mutableEvents.asSharedFlow()

    /**
     * Decodes and publishes [encodedEvent].
     *
     * Returns false when the message cannot be decoded; the connection is then
     * marked failed. A decoded event changes the connection state according to
     * its kind.
     */
    @JvmStatic
    fun onNativeEvent(encodedEvent: String): Boolean {
        val event = try {
            SpotifyPluginCodec.decodeEvent(encodedEvent)
        } catch (_: Throwable) {
            mutableConnection.value = SpotifyPluginConnectionState.FAILED
            return false
        }
        mutableConnection.value = when (event) {
            is SpotifyPluginEvent.Ready -> SpotifyPluginConnectionState.CONNECTING
            is SpotifyPluginEvent.BridgeReady,
            is SpotifyPluginEvent.State,
            is SpotifyPluginEvent.CommandResult,
            is SpotifyPluginEvent.Ended,
            -> SpotifyPluginConnectionState.READY

            is SpotifyPluginEvent.ManagedTabClosed ->
                SpotifyPluginConnectionState.DISCONNECTED

            is SpotifyPluginEvent.Error -> SpotifyPluginConnectionState.FAILED
        }
        mutableEvents.tryEmit(event)
        return true
    }

    /** Marks the bridge disconnected unless it has been disabled. */
    @JvmStatic
    fun markDisconnected() {
        if (mutableConnection.value != SpotifyPluginConnectionState.DISABLED) {
            mutableConnection.value = SpotifyPluginConnectionState.DISCONNECTED
        }
    }

    /** Marks the bridge disabled for this process. */
    @JvmStatic
    fun disable() {
        mutableConnection.value = SpotifyPluginConnectionState.DISABLED
    }
}
