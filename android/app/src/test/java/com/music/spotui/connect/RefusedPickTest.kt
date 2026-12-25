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

package com.music.spotui.connect

import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.SpotifyToken
import com.music.spotui.connect.auth.SpotifyTokenProvider
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.net.DealerTransport
import com.music.spotui.connect.net.HttpResponse
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Astra review M59: a pick from another device that the host refuses (here because the player
 * session is not bound yet) leaves nothing behind. When the listener then plays the same song
 * from the beginning on this phone, no seek to the refused pick's position and no pause follow.
 */
class RefusedPickTest {
    private val trackId = "3tbNLG96G6GNbNVhWJWjqR"

    private val storage = object : ConnectStorage {
        override fun getOrCreateDeviceId(): String = "0123456789abcdef0123456789abcdef01234567"
        override fun getOrCreateObserverId(): String = "hobs_0123456789abcdef0123456789abcdef01234567"
        override fun isConnectEnabled(): Boolean = true
        override fun setConnectEnabled(enabled: Boolean) {}
        override fun getDeviceTypePreference(): String = "smartphone"
        override fun setDeviceTypePreference(raw: String) {}
        override fun loadToken(): Pair<String?, Long> = "ct-token" to Long.MAX_VALUE
        override fun saveToken(token: String, refreshAtEpochMs: Long) {}
        override fun getOrCreateClientDeviceId(): String = "0123456789abcdef0123456789abcdef"
    }

    private val tokens = object : SpotifyTokenProvider {
        override fun currentToken(): SpotifyToken = SpotifyToken(accessToken = "bearer-ok", clientToken = "ct-token")
        override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? = null
        override fun markRejected(accessToken: String) {}
        override fun clearRejection() {}
    }

    private val commands = mutableListOf<ConnectCommand>()
    private var refusedPicks = 0
    private val socket = object : DealerTransport {
        override fun start() {}
        override fun send(text: String): Boolean = true
        override fun close() {}
    }
    private val control = object : ConnectHostControl {
        override fun currentSnapshot(): ConnectSnapshot = snapshot(ConnectPlaybackState.PAUSED, 0L)
        override fun isOtherAudioActive(): Boolean = false
        override fun executeRemoteCommand(command: ConnectCommand): ConnectResult {
            commands.add(command)
            return ConnectResult.ok()
        }
        override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean): ConnectResult {
            refusedPicks++
            return ConnectResult.failure("Playback is not ready")
        }
        override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) = ConnectResult.ok()
        override fun setShuffle(enabled: Boolean) = ConnectResult.ok()
        override fun setRepeatMode(repeatMode: Int) = ConnectResult.ok()
        override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int) = ConnectResult.ok()
    }

    private var clock = 1_000L
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val clientTokenClient = ClientTokenClient(store = storage, transport = { _, _ -> 200 to "{}" })
    private val coordinator = ConnectSessionCoordinator(
        storage = storage,
        tokenProvider = tokens,
        clientTokenClient = clientTokenClient,
        clockElapsedMs = { clock },
        clockEpochMs = { 1_700_000_000_000L + clock },
        manufacturer = "Test",
        model = "Device",
        socketFactory = { _, _, _ -> socket },
        httpClientFactory = { onRejected ->
            ConnectHttpClient(
                clientTokenClient = clientTokenClient,
                onAuthRejected = onRejected,
                transport = { _, _, _, _ -> HttpResponse(code = 200, body = ByteArray(0)) },
            )
        },
        executor = executor,
    )

    @After
    fun tearDown() {
        coordinator.shutdown()
        drain()
        executor.shutdownNow()
    }

    @Test
    fun refusedPickAppliesNoSeekOrPauseToALaterStartOfTheSameSong() {
        coordinator.initialize(control)
        drain()

        coordinator.onMirrorFollow(
            ConnectCommand(
                commandType = ConnectCommandType.PLAY,
                trackUri = "spotify:track:$trackId",
                spotifyTrackId = trackId,
                positionMs = 90_000L,
                boolValue = true,
            ),
        )
        drain()
        assertEquals(1, refusedPicks)

        // The listener opens the app and plays the same song from the beginning.
        clock += 5_000L
        coordinator.onPlaybackSnapshot(snapshot(ConnectPlaybackState.PLAYING, 1_000L))
        drain()
        clock += 6_000L
        coordinator.onPlaybackSnapshot(snapshot(ConnectPlaybackState.PLAYING, 7_000L))
        drain()

        val adjustments = commands.filter {
            it.commandType == ConnectCommandType.SEEK || it.commandType == ConnectCommandType.PAUSE
        }
        assertEquals(emptyList<ConnectCommand>(), adjustments)
    }

    private fun drain() {
        executor.submit {}.get()
    }

    private fun snapshot(state: Int, positionMs: Long) = ConnectSnapshot(
        state = state,
        spotifyTrackId = trackId,
        trackUri = "spotify:track:$trackId",
        positionMs = positionMs,
        durationMs = 180_000L,
        reportableToExternalSync = true,
    )
}
