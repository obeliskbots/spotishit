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

import com.music.spotui.connect.*
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.SpotifyToken
import com.music.spotui.connect.auth.SpotifyTokenProvider
import com.music.spotui.connect.core.ConnectStateMachine
import com.music.spotui.connect.core.ConnectionEffect
import com.music.spotui.connect.core.DealerConnectionState
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.net.DealerTransport
import com.music.spotui.connect.net.HttpResponse
import com.music.spotui.connect.protocol.JsonCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectStateMachineAndCoordinatorTest {

    @Test
    fun stateMachine_transitionsBackoffAndAlternatesHosts() {
        assertEquals(3_000L, ConnectStateMachine.computeBackoffDelayMs(0))
        assertEquals(6_000L, ConnectStateMachine.computeBackoffDelayMs(1))
        assertEquals(12_000L, ConnectStateMachine.computeBackoffDelayMs(2))
        assertEquals(300_000L, ConnectStateMachine.computeBackoffDelayMs(7))
        assertEquals(300_000L, ConnectStateMachine.computeBackoffDelayMs(10))

        val machine = ConnectStateMachine()
        assertTrue(machine.state is DealerConnectionState.Disabled)

        // Enable without token -> WaitingForAuth
        machine.evaluate(enabled = true, token = null, nowMs = 1_000L)
        assertTrue(machine.state is DealerConnectionState.WaitingForAuth)

        // Token arrives -> Connecting to host 0
        val openEffects = machine.evaluate(enabled = true, token = "tok-1", nowMs = 2_000L)
        val open = openEffects.filterIsInstance<ConnectionEffect.OpenSocket>().single()
        assertEquals("dealer.g2.spotify.com", open.host)

        // Socket closes before connection assignment -> BackoffWaiting for host 1
        val closeEffects = machine.onSocketClosed("timeout", nowMs = 3_000L, enabled = true)
        assertEquals(6_000L, closeEffects.filterIsInstance<ConnectionEffect.ScheduleRetry>().single().delayMs)
        val backoff = machine.state as DealerConnectionState.BackoffWaiting
        assertEquals(1, backoff.hostIndex)

        // Retry elapsed -> Connecting to host 1
        val retryOpen = machine.evaluate(enabled = true, token = "tok-1", nowMs = 9_000L)
            .filterIsInstance<ConnectionEffect.OpenSocket>().single()
        assertEquals("dealer.spotify.com", retryOpen.host)

        // Connection assigned -> Connected + RegisterConnectDevice
        val regEffects = machine.onConnectionAssigned("conn-123", nowMs = 9_500L)
        assertEquals(
            "conn-123",
            regEffects.filterIsInstance<ConnectionEffect.RegisterConnectDevice>().single().connectionId,
        )

        // Token rotation sends inactive for old connectionId before re-opening
        val rotateEffects = machine.evaluate(enabled = true, token = "tok-2", nowMs = 10_000L)
        val closeOld = rotateEffects.filterIsInstance<ConnectionEffect.CloseSocket>().single()
        assertEquals("conn-123", closeOld.sendInactiveConnectionId)

        // Logout transitions cleanly
        machine.onConnectionAssigned("conn-456", nowMs = 11_000L)
        val logoutEffects = machine.onLogout()
        assertTrue(machine.state is DealerConnectionState.LoggedOut)
        assertEquals(
            "conn-456",
            logoutEffects.filterIsInstance<ConnectionEffect.CloseSocket>().single().sendInactiveConnectionId,
        )
    }

    /** A server in trouble accepts each connection and drops it a second later, for ten minutes. */
    @Test
    fun stateMachine_waitsLongerForConnectionsThatDoNotLast() {
        val machine = ConnectStateMachine()
        val hosts = ArrayList<String>()
        var now = 0L
        while (now < 600_000L) {
            hosts += machine.evaluate(enabled = true, token = "tok", nowMs = now).filterIsInstance<ConnectionEffect.OpenSocket>().single().host
            machine.onConnectionAssigned("conn-${hosts.size}", nowMs = now)
            now += 1_000L
            now += machine.onSocketClosed("dropped", nowMs = now, enabled = true).filterIsInstance<ConnectionEffect.ScheduleRetry>().single().delayMs
        }
        println("connections in 10 minutes of an outage: ${hosts.size}")
        assertTrue("${hosts.size} connections", hosts.size <= 8)
        assertEquals("the same server first, then the other one", listOf(hosts[0], hosts[0]), hosts.take(2))
        assertEquals(2, hosts.toSet().size)

        // A connection that lasted starts the waits over.
        machine.evaluate(enabled = true, token = "tok", nowMs = now)
        machine.onConnectionAssigned("conn-last", nowMs = now)
        now += ConnectStateMachine.LASTING_MS
        val retry = machine.onSocketClosed("dropped", nowMs = now, enabled = true).filterIsInstance<ConnectionEffect.ScheduleRetry>().single()
        assertEquals(6_000L, retry.delayMs)
    }

    /** Without a token because the sign-in service fails, the phone asks again by itself. */
    @Test
    fun coordinator_asksForATokenAgainWhileTheSignInServiceFails() {
        val rig = ConnectTestRig()
        try {
            rig.signedIn = false
            rig.signInFails = true
            repeat(3) {
                rig.coordinator.onAuthenticationOrModeChanged()
                rig.drain()
            }
            val waits = rig.coordinator.logsSnapshot().mapNotNull { Regex("scheduled retry in (\\d+)ms").find(it)?.groupValues?.get(1)?.toLong() }
            assertEquals(listOf(6_000L, 12_000L, 24_000L), waits)

            // Signed out: nothing is asked again until somebody signs in.
            rig.signInFails = false
            rig.coordinator.onAuthenticationOrModeChanged()
            rig.drain()
            assertEquals(3, rig.coordinator.logsSnapshot().count { "scheduled retry" in it })
        } finally {
            rig.close()
        }
    }

    @Test
    fun clientTokenClient_parsesGrantedTokenPayload() {
        val parsed = ClientTokenClient.parseGrantedToken(
            JsonCodec.stringify(
                JsonCodec.obj(
                    "granted_token" to JsonCodec.obj(
                        "token" to "ct-abc",
                        "refresh_after_seconds" to 7200L,
                    ),
                ),
            ),
        )
        assertEquals("ct-abc" to 7200L, parsed)
    }

    private class InMemoryStorage : ConnectStorage {
        var enabled: Boolean = true
        var deviceType: String = "smartphone"
        private var cachedToken: String? = null
        private var refreshAt: Long = 0L

        override fun getOrCreateDeviceId(): String = "0123456789abcdef0123456789abcdef01234567"
        override fun getOrCreateObserverId(): String = "hobs_0123456789abcdef0123456789abcdef01234567"
        override fun isConnectEnabled(): Boolean = enabled
        override fun setConnectEnabled(enabled: Boolean) { this.enabled = enabled }
        override fun getDeviceTypePreference(): String = deviceType
        override fun setDeviceTypePreference(raw: String) { this.deviceType = raw }
        override fun loadToken(): Pair<String?, Long> = cachedToken to refreshAt
        override fun saveToken(token: String, refreshAtEpochMs: Long) {
            cachedToken = token
            refreshAt = refreshAtEpochMs
        }
        override fun getOrCreateClientDeviceId(): String = "0123456789abcdef0123456789abcdef"
    }

    private class FakeTokenProvider(var token: SpotifyToken?) : SpotifyTokenProvider {
        val rejected = mutableListOf<String>()
        override fun currentToken(): SpotifyToken? = token?.takeUnless { it.accessToken in rejected }
        override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? = null
        override fun markRejected(accessToken: String) { rejected.add(accessToken) }
        override fun clearRejection() { rejected.clear() }
    }

    @Test
    fun coordinator_forwardsConnectCommandAndHandlesClusterTakeover() {
        val storage = InMemoryStorage()
        storage.saveToken("ct-token", Long.MAX_VALUE)
        val tokens = FakeTokenProvider(SpotifyToken(accessToken = "bearer-ok", clientToken = "ct-token"))
        val clientTokenClient = ClientTokenClient(store = storage, transport = { _, _ -> 200 to "{}" })

        val dispatchedCommands = mutableListOf<ConnectCommand>()
        val sentFrames = mutableListOf<String>()
        val httpCalls = mutableListOf<Pair<String, String>>()
        var socketListener: DealerTransport.Listener? = null
        val fakeSocket = object : DealerTransport {
            override fun start() {}
            override fun send(text: String): Boolean {
                sentFrames.add(text)
                return true
            }
            override fun close() {}
        }

        var currentClockMs = 1_000L
        val control = object : ConnectHostControl {
            override fun currentSnapshot(): ConnectSnapshot = ConnectSnapshot(
                state = ConnectPlaybackState.PLAYING,
                positionMs = 15_000L,
            )
            override fun isOtherAudioActive(): Boolean = false
            override fun executeRemoteCommand(command: ConnectCommand): ConnectResult {
                dispatchedCommands.add(command)
                return ConnectResult.ok()
            }
            override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean) = ConnectResult.ok()
            override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) = ConnectResult.ok()
            override fun setShuffle(enabled: Boolean) = ConnectResult.ok()
            override fun setRepeatMode(repeatMode: Int) = ConnectResult.ok()
            override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int) = ConnectResult.ok()
        }
        val statuses = mutableListOf<ConnectStatus>()

        val executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val coordinator = ConnectSessionCoordinator(
            storage = storage,
            tokenProvider = tokens,
            clientTokenClient = clientTokenClient,
            clockElapsedMs = { currentClockMs },
            clockEpochMs = { 1_700_000_000_000L + currentClockMs },
            manufacturer = "Test",
            model = "Device",
            socketFactory = { _, _, listener ->
                socketListener = listener
                fakeSocket
            },
            httpClientFactory = { onRejected ->
                ConnectHttpClient(
                    clientTokenClient = clientTokenClient,
                    onAuthRejected = onRejected,
                    transport = { method, url, _, _ ->
                        httpCalls.add(method to url)
                        HttpResponse(code = 200, body = ByteArray(0))
                    },
                )
            },
            executor = executor,
        )

        coordinator.initialize(control) { statuses.add(it) }
        executor.submit {}.get()

        // Simulate dealer greeting
        socketListener?.onMessage(
            fakeSocket,
            JsonCodec.stringify(
                JsonCodec.obj(
                    "type" to "message",
                    "uri" to "hm://pusher/v1/connections/conn-1",
                ),
            ),
        )
        executor.submit {}.get()
        assertTrue(coordinator.queryStatus().ready)

        // Simulate reportable local playback starting
        currentClockMs = 2_000L
        val trackId = "3tbNLG96G6GNbNVhWJWjqR"
        coordinator.onPlaybackSnapshot(
            ConnectSnapshot(
                state = ConnectPlaybackState.PLAYING,
                spotifyTrackId = trackId,
                trackUri = "spotify:track:$trackId",
                positionMs = 10_000L,
                durationMs = 180_000L,
                reportableToExternalSync = true,
            ),
        )
        executor.submit {}.get()
        assertTrue(httpCalls.any { it.first == "PUT" && it.second.contains("connect-state/v1/devices/") })

        // Simulate remote pause command -> executes host PAUSE & sends dealer reply
        socketListener?.onMessage(
            fakeSocket,
            JsonCodec.stringify(
                JsonCodec.obj(
                    "type" to "request",
                    "key" to "k-pause",
                    "payload" to JsonCodec.obj(
                        "command" to JsonCodec.obj("endpoint" to "pause"),
                    ),
                ),
            ),
        )
        executor.submit {}.get()

        assertEquals(1, dispatchedCommands.size)
        assertEquals(ConnectCommandType.PAUSE, dispatchedCommands[0].commandType)
        assertTrue(sentFrames.any { it.contains("k-pause") && it.contains("\"success\":true") })

        // Simulate foreign cluster takeover outside 1500 ms post-PUT grace window -> pauses local
        currentClockMs = 5_000L
        socketListener?.onMessage(
            fakeSocket,
            JsonCodec.stringify(
                JsonCodec.obj(
                    "type" to "message",
                    "uri" to "hm://connect-state/v1/cluster",
                    "payloads" to JsonCodec.arr(
                        JsonCodec.obj(
                            "update_reason" to "DEVICE_STATE_CHANGED",
                            "devices_that_changed" to JsonCodec.arr("other_speaker"),
                            "cluster" to JsonCodec.obj("active_device_id" to "other_speaker"),
                        ),
                    ),
                ),
            ),
        )
        executor.submit {}.get()

        assertEquals(2, dispatchedCommands.size)
        assertEquals(ConnectCommandType.PAUSE, dispatchedCommands[1].commandType)
        assertEquals("Playback moved to another device", coordinator.queryStatus().statusText)

        coordinator.shutdown()
        executor.submit {}.get()
        executor.shutdownNow()
    }

    @Test
    fun coordinator_ignoresNonReportableSnapshots() {
        val storage = InMemoryStorage()
        storage.saveToken("ct-token", Long.MAX_VALUE)
        val tokens = FakeTokenProvider(SpotifyToken(accessToken = "bearer-ok", clientToken = "ct-token"))
        val clientTokenClient = ClientTokenClient(store = storage, transport = { _, _ -> 200 to "{}" })
        val putBodies = mutableListOf<ByteArray?>()
        var socketListener: DealerTransport.Listener? = null
        val fakeSocket = object : DealerTransport {
            override fun start() {}
            override fun send(text: String): Boolean = true
            override fun close() {}
        }
        val executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val coordinator = ConnectSessionCoordinator(
            storage = storage,
            tokenProvider = tokens,
            clientTokenClient = clientTokenClient,
            clockElapsedMs = { 10_000L },
            clockEpochMs = { 1_700_000_010_000L },
            manufacturer = "Test",
            model = "Device",
            socketFactory = { _, _, listener ->
                socketListener = listener
                fakeSocket
            },
            httpClientFactory = { onRejected ->
                ConnectHttpClient(
                    clientTokenClient = clientTokenClient,
                    onAuthRejected = onRejected,
                    transport = { method, url, _, body ->
                        if (method == "PUT" && url.contains("connect-state/v1/devices/0123")) {
                            putBodies.add(body)
                        }
                        HttpResponse(code = 200, body = ByteArray(0))
                    },
                )
            },
            executor = executor,
        )

        coordinator.initialize(null)
        executor.submit {}.get()
        socketListener?.onMessage(
            fakeSocket,
            JsonCodec.stringify(JsonCodec.obj("type" to "message", "uri" to "hm://pusher/v1/connections/conn-2")),
        )
        executor.submit {}.get()

        val initialPutCount = putBodies.size
        coordinator.onPlaybackSnapshot(
            ConnectSnapshot(
                state = ConnectPlaybackState.PLAYING,
                spotifyTrackId = "3tbNLG96G6GNbNVhWJWjqR",
                trackUri = "spotify:track:3tbNLG96G6GNbNVhWJWjqR",
                positionMs = 12_000L,
                durationMs = 180_000L,
                reportableToExternalSync = false,
            ),
        )
        executor.submit {}.get()

        // No additional active-track PutState triggered for non-reportable sources
        assertEquals(initialPutCount, putBodies.size)
        assertFalse(coordinator.queryStatus().statusText.contains("Active on Spotify Connect"))

        coordinator.shutdown()
        executor.submit {}.get()
        executor.shutdownNow()
    }
}
