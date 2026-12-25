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
package com.music.spotui.cast

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the Cast V2 framing, the receiver and media messages, discovery records and the media server helpers. */
class CastProtocolTest {

    @Test
    fun frameRoundTripsThroughTheWireFormat() {
        val frame = CastFrame("sender-0", "receiver-0", CastMessages.NS_RECEIVER, """{"type":"GET_STATUS","requestId":7,"name":"Küche"}""")
        val out = ByteArrayOutputStream()
        CastWire.write(out, frame)
        val bytes = out.toByteArray()
        val length = ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        assertEquals(bytes.size - 4, length)
        assertEquals(frame, CastWire.read(DataInputStream(ByteArrayInputStream(bytes))))
    }

    @Test
    fun encodingMatchesTheCastMessageFieldLayout() {
        val bytes = CastWire.encode(CastFrame("a", "b", "c", "d"))
        // protocol_version=0, source_id "a", destination_id "b", namespace "c", payload_type=0, payload_utf8 "d"
        val expected = byteArrayOf(0x08, 0x00, 0x12, 0x01, 'a'.code.toByte(), 0x1a, 0x01, 'b'.code.toByte(),
            0x22, 0x01, 'c'.code.toByte(), 0x28, 0x00, 0x32, 0x01, 'd'.code.toByte())
        assertTrue(expected.contentEquals(bytes))
    }

    @Test
    fun binaryOnlyMessagesAreSkippedAndLongPayloadsUseMultiByteLengths() {
        // A message with payload_binary (field 7) and no text payload decodes to null.
        val binary = byteArrayOf(0x08, 0x00, 0x12, 0x01, 'a'.code.toByte(), 0x28, 0x01, 0x3a, 0x02, 0x01, 0x02)
        assertNull(CastWire.decode(binary))
        val payload = "x".repeat(300)
        val decoded = CastWire.decode(CastWire.encode(CastFrame("s", "d", "n", payload)))
        assertEquals(payload, decoded?.payload)
    }

    @Test
    fun loadCarriesMusicMetadataAndPosition() {
        val media = CastMediaInfo("http://10.0.0.2:4000/cast/t/k", "audio/flac", "Song", "Artist", "Album", "https://i.example/c.jpg", 200_500L)
        val load = CastMessages.load("session-1", media, 12_250L, autoplay = false)
        assertEquals("LOAD", load.getString("type"))
        assertEquals("session-1", load.getString("sessionId"))
        assertEquals(12.25, load.getDouble("currentTime"), 0.0001)
        assertFalse(load.getBoolean("autoplay"))
        val info = load.getJSONObject("media")
        assertEquals("http://10.0.0.2:4000/cast/t/k", info.getString("contentId"))
        assertEquals("BUFFERED", info.getString("streamType"))
        assertEquals("audio/flac", info.getString("contentType"))
        assertEquals(200.5, info.getDouble("duration"), 0.0001)
        val metadata = info.getJSONObject("metadata")
        assertEquals(3, metadata.getInt("metadataType"))
        assertEquals("https://i.example/c.jpg", metadata.getJSONArray("images").getJSONObject(0).getString("url"))
        // Artwork that the receiver cannot fetch is left out.
        val local = CastMessages.load("s", media.copy(imageUrl = "content://media/1"), 0L, true)
        assertFalse(local.getJSONObject("media").getJSONObject("metadata").has("images"))
    }

    @Test
    fun receiverStatusReadsTheAppWithATransportAndTheVolume() {
        val json = JSONObject(
            """{"type":"RECEIVER_STATUS","requestId":3,"status":{"applications":[
               {"appId":"E8C28D3C","displayName":"Backdrop","sessionId":"b"},
               {"appId":"CC1AD845","displayName":"Default Media Receiver","sessionId":"s-1","transportId":"web-5"}],
               "volume":{"level":0.35,"muted":false,"stepInterval":0.04}}}""",
        )
        val status = CastMessages.receiverStatus(json)
        assertNotNull(status)
        assertEquals("CC1AD845", status!!.app?.appId)
        assertEquals("web-5", status.app?.transportId)
        assertEquals(0.35f, status.volume, 0.0001f)
        assertEquals(0.04f, status.stepInterval, 0.0001f)
        assertNull(CastMessages.receiverStatus(JSONObject("""{"type":"MEDIA_STATUS"}""")))
        val idle = CastMessages.receiverStatus(JSONObject("""{"type":"RECEIVER_STATUS","status":{"volume":{"level":1.0,"muted":true}}}"""))
        assertNull(idle?.app)
        assertTrue(idle!!.muted)
    }

    @Test
    fun mediaStatusReadsStateTimeAndEnd() {
        val playing = CastMessages.mediaStatus(
            JSONObject("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":4,"playerState":"PLAYING","currentTime":61.5,
               "media":{"contentId":"http://x/a","duration":180.25}}]}"""),
        )
        assertEquals(4, playing?.mediaSessionId)
        assertTrue(playing!!.playing)
        assertEquals(61_500L, playing.currentTimeMs)
        assertEquals(180_250L, playing.durationMs)
        assertEquals("http://x/a", playing.contentId)
        val done = CastMessages.mediaStatus(
            JSONObject("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":4,"playerState":"IDLE","idleReason":"FINISHED"}]}"""),
        )
        assertTrue(done!!.idle)
        assertEquals(CastMediaStatus.FINISHED, done.idleReason)
        assertNull(CastMessages.mediaStatus(JSONObject("""{"type":"MEDIA_STATUS","status":[]}""")))
    }

    @Test
    fun discoveryRecordsBecomeDevices() {
        val speaker = CastDiscovery.deviceFrom(
            "Google-Nest-Mini-abc123",
            "192.168.1.30",
            8009,
            mapOf("id" to "abc123", "fn" to "Kitchen speaker", "md" to "Google Nest Mini", "ca" to "199172"),
        )
        assertEquals("abc123", speaker?.id)
        assertEquals("Kitchen speaker", speaker?.name)
        assertFalse(speaker!!.video)
        assertEquals("cast:abc123", speaker.outputId)
        val screen = CastDiscovery.deviceFrom("Chromecast-1", "192.168.1.31", 8009, mapOf("ca" to "201221"))
        assertTrue(screen!!.video)
        assertEquals("Chromecast", screen.name)
        assertNull(CastDiscovery.deviceFrom("x", "", 8009, emptyMap()))
        val group = CastDiscovery.deviceFrom("Google-Cast-Group-1", "192.168.1.30", 32187, mapOf("fn" to "Downstairs"))
        assertEquals(32187, group?.port)
    }

    @Test
    fun speakersAddedByAddressSurviveARoundTrip() {
        val list = listOf(
            CastDiscovery.manualDevice("Kitchen", "192.168.1.20", 8009),
            CastDiscovery.manualDevice("", "10.0.0.5", 9000),
        )
        val back = CastDiscovery.decodeManual(CastDiscovery.encodeManual(list))
        assertEquals(list, back)
        assertEquals("10.0.0.5", back[1].name)
        assertTrue(back.all { it.manual })
        assertTrue(CastDiscovery.decodeManual("not json").isEmpty())
    }

    @Test
    fun mediaServerHelpersReadHeadersAndMapContentTypes() {
        val head = "HTTP/1.1 206 Partial Content\r\nContent-Type: audio/x-flac\r\nX-Spotishit-Mime: audio/flac\r\n\r\n"
        val parsed = CastMediaServer.parseHead(head.toByteArray())
        assertEquals(206, parsed?.first)
        assertEquals("audio/flac", parsed?.second?.get("x-spotishit-mime"))
        assertNull(CastMediaServer.parseHead("garbage".toByteArray()))
        assertEquals("audio/flac", CastMediaServer.castContentType("audio/x-flac"))
        assertEquals("audio/mp4", CastMediaServer.castContentType("audio/x-m4a; codecs=mp4a"))
        assertEquals("audio/mpeg", CastMediaServer.castContentType("application/octet-stream"))
        assertEquals("audio/webm", CastMediaServer.castContentType("video/webm"))
        assertEquals("audio/ogg", CastMediaServer.castContentType("audio/ogg"))
        // Paths outside the current token are never served.
        assertNull(CastMediaServer.songFor("/cast//abc"))
        assertNull(CastMediaServer.songFor("/etc/passwd"))
    }

    @Test
    fun channelConnectsAnswersPingsAndMatchesRequests() {
        val server = ServerSocket(0)
        val seen = CopyOnWriteArrayList<CastFrame>()
        val pong = CountDownLatch(1)
        val receiver = Thread {
            server.accept().use { socket ->
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val output = socket.getOutputStream()
                // The receiver pings first; the sender must answer.
                CastWire.write(output, CastFrame("receiver-0", "sender-0", CastMessages.NS_HEARTBEAT, """{"type":"PING"}"""))
                while (true) {
                    val frame = runCatching { CastWire.read(input) }.getOrNull() ?: break
                    seen += frame
                    val json = JSONObject(frame.payload)
                    when (json.optString("type")) {
                        "PONG" -> pong.countDown()
                        "GET_STATUS" -> CastWire.write(
                            output,
                            CastFrame("receiver-0", "sender-0", CastMessages.NS_RECEIVER,
                                """{"type":"RECEIVER_STATUS","requestId":${json.getInt("requestId")},"status":{"volume":{"level":0.5}}}"""),
                        )
                    }
                }
            }
        }
        receiver.isDaemon = true
        receiver.start()
        val closed = CountDownLatch(1)
        val messages = CopyOnWriteArrayList<JSONObject>()
        val channel = CastChannel(
            "127.0.0.1",
            server.localPort,
            object : CastChannel.Listener {
                override fun onMessage(frame: CastFrame, json: JSONObject) { messages += json }
                override fun onClosed(error: Throwable?) { closed.countDown() }
            },
            connector = { host, port -> Socket(host, port) },
        )
        channel.open()
        val answer = channel.request(CastMessages.NS_RECEIVER, CastMessages.RECEIVER_ID, CastMessages.getReceiverStatus(), 5_000L)
        assertEquals(0.5f, CastMessages.receiverStatus(answer!!)!!.volume, 0.0001f)
        assertTrue(pong.await(5, TimeUnit.SECONDS))
        val first = seen.first()
        assertEquals(CastMessages.NS_CONNECTION, first.namespace)
        assertEquals("CONNECT", JSONObject(first.payload).getString("type"))
        assertTrue(messages.any { it.optString("type") == "RECEIVER_STATUS" })
        channel.close()
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertTrue(seen.any { JSONObject(it.payload).optString("type") == "CLOSE" } || !channel.isOpen)
        server.close()
    }
}
