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
import com.music.spotui.playcount.MirrorList
import com.music.spotui.playcount.PageOptions
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks that the play count page (`com.music.spotui.playcount.PlayCountMirror`) and Spotishit's
 * own Spotify Connect device do not get in each other's way.
 */
class PlayCountConnectTest {
    private val pageId = "fedcba9876543210fedcba9876543210fedcba98"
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
    private val plays = mutableListOf<String?>()
    private val puts = mutableListOf<String>()
    private val posts = mutableListOf<String>()
    private val bodies = mutableListOf<String>()
    private var socketListener: DealerTransport.Listener? = null
    private val socket = object : DealerTransport {
        override fun start() {}
        override fun send(text: String): Boolean = true
        override fun close() {}
    }
    private val control = object : ConnectHostControl {
        override fun currentSnapshot(): ConnectSnapshot = playing()
        override fun isOtherAudioActive(): Boolean = false
        override fun executeRemoteCommand(command: ConnectCommand): ConnectResult {
            commands.add(command)
            return ConnectResult.ok()
        }
        override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean): ConnectResult {
            plays.add(trackUri)
            return ConnectResult.ok()
        }
        override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) = ConnectResult.ok()
        override fun setShuffle(enabled: Boolean) = ConnectResult.ok()
        override fun setRepeatMode(repeatMode: Int) = ConnectResult.ok()
        override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int) = ConnectResult.ok()
    }

    private var clock = 1_000L
    @Volatile private var holds = false
    @Volatile private var pageIds: Set<String> = emptySet()

    /** What a command to another device is answered with; null for a connection that is lost meanwhile. */
    @Volatile private var reply: Int? = 200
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
        socketFactory = { _, _, listener ->
            socketListener = listener
            socket
        },
        httpClientFactory = { onRejected ->
            ConnectHttpClient(
                clientTokenClient = clientTokenClient,
                onAuthRejected = onRejected,
                transport = { method, url, _, body ->
                    if (method == "POST" && body != null) bodies.add(String(body))
                    if (method == "PUT" && url.contains("connect-state/v1/devices/0123")) puts.add(url)
                    if (method == "POST") posts.add(url)
                    val code = if (method == "POST") reply ?: throw java.io.IOException("connection lost") else 200
                    HttpResponse(code = code, body = ByteArray(0))
                },
            )
        },
        executor = executor,
        mirrorHolds = { holds },
        mirrorDeviceIds = { pageIds },
    )

    @After
    fun tearDown() {
        coordinator.shutdown()
        drain()
        executor.shutdownNow()
    }

    private fun drain() {
        executor.submit {}.get()
    }

    private fun playing() = ConnectSnapshot(
        state = ConnectPlaybackState.PLAYING,
        spotifyTrackId = trackId,
        trackUri = "spotify:track:$trackId",
        positionMs = 10_000L,
        durationMs = 180_000L,
        reportableToExternalSync = true,
    )

    private fun connectAndPlay() {
        coordinator.initialize(control)
        drain()
        socketListener!!.onMessage(
            socket,
            JsonCodec.stringify(JsonCodec.obj("type" to "message", "uri" to "hm://pusher/v1/connections/conn-1")),
        )
        drain()
        clock = 2_000L
        coordinator.onPlaybackSnapshot(playing())
        drain()
    }

    private fun cluster(activeId: String) {
        socketListener!!.onMessage(
            socket,
            JsonCodec.stringify(
                JsonCodec.obj(
                    "type" to "message",
                    "uri" to "hm://connect-state/v1/cluster",
                    "payloads" to JsonCodec.arr(
                        JsonCodec.obj(
                            "update_reason" to "DEVICE_STATE_CHANGED",
                            "devices_that_changed" to JsonCodec.arr(activeId),
                            "cluster" to JsonCodec.obj("active_device_id" to activeId),
                        ),
                    ),
                ),
            ),
        )
        drain()
    }

    private fun pageCommand(sentBy: String, command: Any?) = JsonCodec.stringify(
        JsonCodec.obj(
            "type" to "request",
            "key" to "k-1",
            "uri" to "hm://connect-state/v1/player/command",
            "message_ident" to "hm://connect-state/v1/player/command",
            "payload" to JsonCodec.obj(
                "message_id" to 7,
                "sent_by_device_id" to sentBy,
                "command" to command,
            ),
        ),
    )

    @Test
    fun pageBecomingActive_isNotATakeover() {
        connectAndPlay()
        pageIds = setOf(pageId)
        holds = true
        coordinator.onMirrorChanged()
        drain()

        clock = 6_000L
        cluster(pageId)
        assertTrue("the page is this phone's own device", commands.isEmpty())
        assertEquals("Playing on Spotify as Spotishit", coordinator.queryStatus().statusText)
        assertEquals(ConnectGlyphs.PHONE, coordinator.miniPlayerOutput())
    }

    @Test
    fun foreignTakeover_stillPausesWhileThePageHolds() {
        connectAndPlay()
        pageIds = setOf(pageId)
        holds = true
        coordinator.onMirrorChanged()
        drain()

        clock = 6_000L
        cluster("other_speaker")
        assertEquals(listOf(ConnectCommandType.PAUSE), commands.map { it.commandType })
    }

    @Test
    fun holding_stopsTheActiveRefreshAndLettingGoReactivates() {
        connectAndPlay()
        val putsBefore = puts.size
        holds = true
        coordinator.onMirrorChanged()
        drain()
        assertTrue("an inactive state is sent once", puts.size == putsBefore + 1)

        // While the page holds, new snapshots do not make this device active again.
        clock = 3_000L
        coordinator.onPlaybackSnapshot(playing().copy(positionMs = 11_000L))
        drain()
        clock = 4_000L
        coordinator.onPlaybackSnapshot(playing().copy(positionMs = 40_000L))
        drain()

        holds = false
        coordinator.onMirrorChanged()
        drain()
        assertTrue("the device reports its state again", puts.size > putsBefore + 1)
    }

    @Test
    fun pageCommands_fromOtherDevicesRunOnSpotishit() {
        connectAndPlay()
        coordinator.onMirrorCommand(pageCommand("phone_app_device", JsonCodec.obj("endpoint" to "pause")), ignoreTrackId = null)
        drain()
        assertEquals(listOf(ConnectCommandType.PAUSE), commands.map { it.commandType })
    }

    @Test
    fun pageCommands_fromThisPhoneAreNotRepeated() {
        connectAndPlay()
        coordinator.onMirrorCommand(
            pageCommand("hobs_0123456789abcdef0123456789abcdef01234567", JsonCodec.obj("endpoint" to "pause")),
            ignoreTrackId = null,
        )
        drain()
        assertTrue(commands.isEmpty())
    }

    @Test
    fun pageCommands_theOwnStartIsNotRepeated() {
        connectAndPlay()
        val play = JsonCodec.obj(
            "endpoint" to "play",
            "context" to JsonCodec.obj("uri" to "spotify:track:$trackId"),
            "options" to JsonCodec.obj("skip_to" to JsonCodec.obj("track_uri" to "spotify:track:$trackId")),
        )
        coordinator.onMirrorCommand(pageCommand("web_api", play), ignoreTrackId = trackId)
        drain()
        assertTrue(plays.isEmpty())

        val other = "4uLU6hMCjMI75M1A2tKUQC"
        val pick = JsonCodec.obj(
            "endpoint" to "play",
            "context" to JsonCodec.obj("uri" to "spotify:track:$other"),
            "options" to JsonCodec.obj("skip_to" to JsonCodec.obj("track_uri" to "spotify:track:$other")),
        )
        coordinator.onMirrorCommand(pageCommand("phone_app_device", pick), ignoreTrackId = trackId)
        drain()
        assertEquals(listOf<String?>("spotify:track:$other"), plays)
    }

    @Test
    fun pageDevice_isNotOfferedAsAnOutput() {
        connectAndPlay()
        pageIds = setOf(pageId)
        assertFalse(coordinator.getRemoteDevices().any { it.deviceId == pageId })
    }

    @Test
    fun startOnThePage_isNotRememberedAsASelectedOutput() {
        connectAndPlay()
        pageIds = setOf(pageId)
        holds = true
        val result = coordinator.playOnMirrorDevice(pageId, trackId, 12_000L)
        assertTrue(result.isSuccess)
        assertTrue(posts.any { it.endsWith("/to/$pageId") })

        // A later local snapshot must not send a pause to the page (a selected output would get one).
        clock = 20_000L
        coordinator.onPlaybackSnapshot(playing().copy(positionMs = 30_000L))
        drain()
        assertEquals(1, posts.count { it.endsWith("/to/$pageId") })
    }

    /** A start without a reply can still reach Spotify, whose answer is then not another app's request. */
    @Test
    fun startThatLosesTheConnection_isToldApartFromARefusedOne() {
        connectAndPlay()
        pageIds = setOf(pageId)
        reply = 404
        val refused = coordinator.playOnMirrorDevice(pageId, trackId, 0L)
        assertFalse(refused.isSuccess)
        assertFalse(refused.unanswered)
        reply = null
        val lost = coordinator.playOnMirrorDevice(pageId, trackId, 0L)
        assertFalse(lost.isSuccess)
        assertTrue(lost.unanswered)
    }

    /** The page gets Spotishit's queue and settings, so a desktop's Next and Previous have songs to go to. */
    @Test
    fun startWithAList_namesTheQueueInItsOwnOrder() {
        connectAndPlay()
        pageIds = setOf(pageId)
        val other = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
        val list = MirrorList("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M", listOf(other, "spotify:track:$trackId", other), 1)
        assertTrue(coordinator.playOnMirrorDevice(pageId, trackId, 0L, list, PageOptions(shuffle = true, repeat = 2)).isSuccess)
        val command = JsonCodec.parseObjectOrNull(bodies.last { "\"play\"" in it })!!.optObject("command")!!
        val context = command.optObject("context")!!
        assertEquals(list.contextUri, context.optString("uri"))
        assertFalse("an address would be loaded instead of these songs", context.has("url"))
        val songs = context.optArray("pages")!!.optObject(0)!!.optArray("tracks")!!
        assertEquals(list.tracks, songs.items.indices.map { songs.optObject(it)!!.optString("uri") })
        val options = command.optObject("options")!!
        assertEquals(1, options.optObject("skip_to")!!.optInt("track_index", -1))
        assertEquals("spotify:track:$trackId", options.optObject("skip_to")!!.optString("track_uri"))
        val override = options.optObject("player_options_override")!!
        assertEquals(
            listOf(true, false, true),
            listOf("shuffling_context", "repeating_context", "repeating_track").map { override.optBoolean(it, false) },
        )
    }
}
