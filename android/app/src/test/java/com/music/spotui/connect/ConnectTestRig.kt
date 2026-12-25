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
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.ProtoReader
import com.music.spotui.connect.protocol.ProtoWriter
import com.music.spotui.connect.protocol.WireField
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A [ConnectSessionCoordinator] with a fake dealer connection, fake requests and a fake player, for
 * tests of what the phone tells the account about itself while another device plays.
 */
internal class ConnectTestRig(pendingStartMs: Long = 20_000L) {
    val phoneId = "0123456789abcdef0123456789abcdef01234567"
    val desktopId = "de5c70b0de5c70b0de5c70b0de5c70b0de5c70b0"
    val oldTrack = "3tbNLG96G6GNbNVhWJWjqR"
    val desktopTrack = "4uLU6hMCjMI75M1A2tKUQC"

    /** The address of what the desktop plays, a song unless a test names an episode. */
    @Volatile var desktopUri = "spotify:track:$desktopTrack"

    /** One state the phone sent: whether it called itself active, and the track it named. */
    data class Put(val active: Boolean, val trackUri: String?, val reason: Long)

    val puts = CopyOnWriteArrayList<Put>()
    val commands = CopyOnWriteArrayList<ConnectCommand>()
    val plays = CopyOnWriteArrayList<ConnectCommand>()
    val transfers = CopyOnWriteArrayList<ConnectCommand>()
    val replies = CopyOnWriteArrayList<String>()

    /** Address and body of each command sent to another device. */
    val posts = CopyOnWriteArrayList<Pair<String, String>>()

    /** Keeps the answers to these commands back until it is counted down. */
    @Volatile var holdPosts: CountDownLatch? = null

    /** What the coordinator said other devices play, in order. */
    val remote = CopyOnWriteArrayList<RemotePlayback?>()
    val shuffles = CopyOnWriteArrayList<Boolean>()
    val repeats = CopyOnWriteArrayList<Int>()

    /** The device the account's service names as active when it answers a state or a read. */
    @Volatile var serviceActive: String? = null
    @Volatile var servicePlaying = true
    @Volatile var observerFails = false

    /** How far the service's clock is ahead of the phone's, and how old the state is that a read returns. */
    @Volatile var serviceAheadMs = 0L
    @Volatile var stateAgeMs = 0L

    /** How many of the phone's next states the service does not accept. */
    @Volatile var lostPuts = 0
    @Volatile var clock = 1_000L
    @Volatile var holds = false
    @Volatile var pageIds: Set<String> = emptySet()
    @Volatile var pausedReleaseMs = 300_000L

    /** Whether there is a token, and whether it is missing because the sign-in service fails. */
    @Volatile var signedIn = true
    @Volatile var signInFails = false

    @Volatile private var listener: DealerTransport.Listener? = null
    @Volatile private var socket: DealerTransport? = null
    private var connections = 0
    val executor = ScheduledThreadPoolExecutor(1)

    private val storage = object : ConnectStorage {
        override fun getOrCreateDeviceId(): String = phoneId
        override fun getOrCreateObserverId(): String = "hobs_$phoneId"
        override fun isConnectEnabled(): Boolean = true
        override fun setConnectEnabled(enabled: Boolean) {}
        override fun getDeviceTypePreference(): String = "smartphone"
        override fun setDeviceTypePreference(raw: String) {}
        override fun loadToken(): Pair<String?, Long> = "ct-token" to Long.MAX_VALUE
        override fun saveToken(token: String, refreshAtEpochMs: Long) {}
        override fun getOrCreateClientDeviceId(): String = "0123456789abcdef0123456789abcdef"
    }

    private val tokens = object : SpotifyTokenProvider {
        override fun currentToken(): SpotifyToken? =
            if (signedIn) SpotifyToken(accessToken = "bearer-ok", clientToken = "ct-token") else null
        override fun serviceFails(): Boolean = signInFails
        override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? = null
        override fun markRejected(accessToken: String) {}
        override fun clearRejection() {}
    }

    private val control = object : ConnectHostControl {
        override fun currentSnapshot(): ConnectSnapshot = paused()
        override fun isOtherAudioActive(): Boolean = false
        override fun executeRemoteCommand(command: ConnectCommand): ConnectResult {
            commands.add(command)
            return ConnectResult.ok()
        }
        override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean): ConnectResult {
            plays.add(ConnectCommand(ConnectCommandType.PLAY, trackUri = trackUri, queueIndex = trackIndex, positionMs = positionMs, boolValue = startPaused, contextUri = contextUri))
            return ConnectResult.ok()
        }
        override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean): ConnectResult {
            transfers.add(ConnectCommand(ConnectCommandType.TRANSFER, trackUri = trackUri, positionMs = positionMs, boolValue = startPaused))
            return ConnectResult.ok()
        }
        override fun setShuffle(enabled: Boolean) = ConnectResult.ok().also { shuffles.add(enabled) }
        override fun setRepeatMode(repeatMode: Int) = ConnectResult.ok().also { repeats.add(repeatMode) }
        override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int) = ConnectResult.ok()
    }

    private val clientTokenClient = ClientTokenClient(store = storage, transport = { _, _ -> 200 to "{}" })
    val coordinator = ConnectSessionCoordinator(
        storage = storage,
        tokenProvider = tokens,
        clientTokenClient = clientTokenClient,
        clockElapsedMs = { clock },
        clockEpochMs = { 1_700_000_000_000L + clock },
        manufacturer = "Test",
        model = "Device",
        socketFactory = { _, _, l ->
            listener = l
            object : DealerTransport {
                override fun start() {}
                override fun send(text: String): Boolean = replies.add(text)
                override fun close() {}
            }.also { socket = it }
        },
        httpClientFactory = { onRejected ->
            ConnectHttpClient(clientTokenClient = clientTokenClient, onAuthRejected = onRejected, transport = { method, url, _, body -> answer(method, url, body) })
        },
        executor = executor,
        mirrorHolds = { holds },
        mirrorDeviceIds = { pageIds },
        onRemotePlayback = { remote.add(it) },
        pausedReleaseMs = { pausedReleaseMs },
        pendingStartMs = pendingStartMs,
    )

    private fun answer(method: String, url: String, body: ByteArray?): HttpResponse {
        if (method == "PUT" && url.endsWith("/devices/$phoneId")) {
            if (lostPuts > 0) {
                lostPuts--
                return HttpResponse(503, ByteArray(0))
            }
            puts.add(readPut(body!!))
            return HttpResponse(200, clusterBytes())
        }
        if (method == "PUT" && url.contains("/devices/hobs_")) {
            if (observerFails) return HttpResponse(503, ByteArray(0))
            return HttpResponse(200, JsonCodec.stringify(clusterJson("devices")).toByteArray())
        }
        if (method == "POST") {
            posts.add(url to String(body ?: ByteArray(0)))
            holdPosts?.await(10, TimeUnit.SECONDS)
        }
        return HttpResponse(200, ByteArray(0))
    }

    private fun readPut(body: ByteArray): Put {
        val fields = ProtoReader.decodeFields(body)
        fun varint(n: Int) = (fields.firstOrNull { it.number == n } as? WireField.Varint)?.value ?: 0L
        val player = ProtoReader.findBytes(ProtoReader.findBytes(body, 2), 2)
        return Put(varint(4) != 0L, ProtoReader.findString(ProtoReader.findBytes(player, 7), 1), varint(5))
    }

    /** The cluster the service answers a state with. */
    private fun clusterBytes(): ByteArray {
        val id = serviceActive ?: return ByteArray(0)
        val state = ProtoWriter()
            .varint(1, 1_700_000_000_000L + clock)
            .string(2, "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")
            .message(7, ProtoWriter().string(1, desktopUri))
            .varint(10, 5_000L).varint(11, 200_000L).bool(12, true).bool(13, !servicePlaying)
        return ProtoWriter().string(2, id).message(3, state)
            .varint(9, 1_700_000_000_000L + clock + serviceAheadMs).toByteArray()
    }

    private fun clusterJson(deviceKey: String) = JsonCodec.obj(
        "active_device_id" to serviceActive.orEmpty(),
        "server_timestamp_ms" to (1_700_000_000_000L + clock + serviceAheadMs).toString(),
        "player_state" to JsonCodec.obj(
            "timestamp" to (1_700_000_000_000L + clock + serviceAheadMs - stateAgeMs).toString(),
            "context_uri" to "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
            "track" to JsonCodec.obj("uri" to desktopUri),
            "position_as_of_timestamp" to "5000",
            "duration" to "200000",
            "is_playing" to true,
            "is_paused" to !servicePlaying,
        ),
        deviceKey to JsonCodec.obj(
            desktopId to JsonCodec.obj("device_id" to desktopId, "name" to "Desk", "device_type" to "COMPUTER"),
        ),
    )

    fun drain() {
        executor.submit {}.get()
    }

    /** Waits until [condition] holds, for work the coordinator schedules a moment ahead. */
    fun await(timeoutMs: Long = 4_000L, condition: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    fun start() {
        coordinator.initialize(control)
        drain()
        greet()
    }

    /** The dealer assigns a connection id, after which the phone registers itself. */
    fun greet() {
        message(JsonCodec.obj("type" to "message", "uri" to "hm://pusher/v1/connections/conn-${++connections}"))
    }

    fun message(json: Any) {
        listener!!.onMessage(socket!!, JsonCodec.stringify(json as com.music.spotui.connect.protocol.JsonValue))
        drain()
    }

    /** One beat of the open connection, which the coordinator otherwise plans every 30 seconds. */
    fun beat() {
        executor.submit(coordinator::keepConnection).get()
    }

    /** The connection drops and a new one is opened once the wait is over. */
    fun reconnect() {
        listener!!.onClosed(socket!!, "test")
        drain()
        clock += 60_000L
        coordinator.onAuthenticationOrModeChanged()
        drain()
        greet()
    }

    fun clusterUpdate(activeId: String) {
        serviceActive = activeId
        message(clusterMessage(activeId))
    }

    private fun clusterMessage(activeId: String) = JsonCodec.obj(
        "type" to "message",
        "uri" to "hm://connect-state/v1/cluster",
        "payloads" to JsonCodec.arr(
            JsonCodec.obj(
                "update_reason" to "DEVICE_STATE_CHANGED",
                "devices_that_changed" to JsonCodec.arr(activeId),
                "cluster" to clusterJson("device"),
            ),
        ),
    )

    /** The same update twice, as the service sends it: 30 ms after the protobuf message as JSON. The second is returned instead with [holdSecond]. */
    fun clusterUpdateInBothForms(activeId: String, holdSecond: Boolean = false): Any? {
        serviceActive = activeId
        val update = ProtoWriter().bytes(1, clusterBytes()).varint(2, 2L).string(4, activeId).toByteArray()
        val json = clusterMessage(activeId)
        message(
            JsonCodec.obj(
                "type" to "message",
                "uri" to "hm://connect-state/v1/cluster",
                "payloads" to JsonCodec.arr(java.util.Base64.getEncoder().encodeToString(update)),
            ),
        )
        clock += 30L
        if (holdSecond) return json
        message(json)
        return null
    }

    fun command(command: Any?, key: String = "k") = message(
        JsonCodec.obj(
            "type" to "request",
            "key" to key,
            "payload" to JsonCodec.obj("message_id" to 5, "sent_by_device_id" to desktopId, "command" to command),
        ),
    )

    fun playing(trackId: String = oldTrack, positionMs: Long = 10_000L) = ConnectSnapshot(
        state = ConnectPlaybackState.PLAYING,
        spotifyTrackId = trackId,
        trackUri = com.music.spotui.connect.protocol.TrackUri.itemUri(trackId),
        positionMs = positionMs,
        durationMs = 180_000L,
        reportableToExternalSync = true,
    )

    fun paused(trackId: String = oldTrack, positionMs: Long = 39_647L) =
        playing(trackId, positionMs).copy(state = ConnectPlaybackState.PAUSED)

    fun snapshot(snapshot: ConnectSnapshot) {
        coordinator.onPlaybackSnapshot(snapshot)
        drain()
    }

    fun close() {
        coordinator.shutdown()
        drain()
        executor.shutdownNow()
    }
}
