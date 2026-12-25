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
package com.music.spotui.orpheon

import android.app.Application
import android.util.Base64
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.media.PluginStreamBridge
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks the stream forms Orpheon extensions answer with besides a plain file: HLS playlists and
 * lossless DASH manifests, and the response header names scripts read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonStreamFormatsTest {

    private lateinit var app: Application
    private lateinit var folder: File
    private lateinit var server: ServerSocket
    private var engine: OrpheonEngine? = null

    /** Playlist the local server answers for `/song.m3u8`: 20 segments of 10 s. */
    private val playlist = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n")
        repeat(20) { append("#EXTINF:10.0,\nhttps://cdn.example.com/seg$it.aac\n") }
        append("#EXT-X-ENDLIST\n")
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        folder = Files.createTempDirectory("orpheon-formats").toFile()
        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = playlist.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/vnd.apple.mpegurl\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    it.getOutputStream().apply {
                        write(head.toByteArray(Charsets.ISO_8859_1))
                        write(body)
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After
    fun tearDown() {
        engine?.close()
        server.close()
        folder.deleteRecursively()
    }

    @Test
    fun responseHeaderNamesAreLowerCaseWithRepeatedValuesJoined() {
        val headers = Headers.Builder()
            .add("Content-Range", "bytes 0-511/3253669")
            .add("Set-Thing", "a")
            .add("set-thing", "b")
            .build()
        val map = responseHeaderMap(headers)
        assertEquals("bytes 0-511/3253669", map["content-range"])
        assertEquals("a, b", map["set-thing"])
        assertFalse(map.containsKey("Content-Range"))
    }

    @Test
    fun segmentedStreamsAreRecognised() {
        assertTrue(PluginStreamBridge.isHlsStream("https://x.example/a.m3u8?sig=1", null))
        assertTrue(PluginStreamBridge.isHlsStream("https://x.example/playlist", "application/x-mpegURL"))
        assertFalse(PluginStreamBridge.isHlsStream("https://x.example/a.m4a", "audio/mp4"))
        assertTrue(PluginStreamBridge.isDashStream("data:application/dash+xml;base64,AAAA", null))
        assertTrue(PluginStreamBridge.isSegmentedStream("https://x.example/m", "application/dash+xml"))
        assertFalse(PluginStreamBridge.isSegmentedStream("https://x.example/a.flac", "audio/flac"))
    }

    @Test
    fun dashManifestIsCheckedAndCarriedAsADataAddress() {
        val manifest = OrpheonDash.parse(encode(mpd("PT3M20.04S", "https://cdn.example.com/")))
        assertNotNull(manifest)
        assertEquals(200_040L, manifest!!.durationMs)
        assertTrue(manifest.flac)
        assertTrue(OrpheonDash.isDataUri(manifest.dataUri))
        assertEquals(manifest.xml, String(OrpheonDash.bytesOf(manifest.dataUri)!!, Charsets.UTF_8))
        assertEquals(3_723_500L, OrpheonDash.durationMs("""<MPD mediaPresentationDuration="PT1H2M3.5S">"""))
    }

    @Test
    fun dashManifestWithPlainHttpSegmentsOrNoTemplateIsRefused() {
        assertNull(OrpheonDash.parse(encode(mpd("PT3M20S", "http://cdn.example.com/"))))
        assertNull(OrpheonDash.parse(encode("<MPD><Period/></MPD>")))
        assertNull(OrpheonDash.parse("not base64 at all %%%"))
    }

    @Test
    fun dashManifestThePlayerCannotReadIsRefused() {
        val good = mpd("PT3M20S", "https://cdn.example.com/")
        assertNotNull(OrpheonDash.parse(encode(good)))
        assertNull("not well-formed", OrpheonDash.parse(encode(good.removeSuffix("</MPD>").trimEnd() + "</Broken>")))
        assertNull("a number that is none", OrpheonDash.parse(encode(good.replace(Regex("timescale=\"\\d+\""), "timescale=\"x\""))))
        assertNull("a live manifest", OrpheonDash.parse(encode(good.replace("type=\"static\"", "type=\"dynamic\""))))
    }

    @Test
    fun dashAnswerBecomesALosslessStreamAndAWrongLengthIsRefused() = runBlocking {
        val good = provider("return { manifest: '${encode(mpd("PT3M20S", "https://cdn.example.com/"))}' };")
            .resolveStream(track(PluginContract.Quality.LOSSLESS, "d1"), null)
        assertTrue("a DASH FLAC answer plays at a lossless tier", good is PluginHostResult.Success)
        val stream = (good as PluginHostResult.Success).value
        assertEquals(OrpheonDash.MIME_TYPE, stream.audio?.mimeType)
        assertEquals(true, stream.audio?.lossless)
        assertTrue(OrpheonDash.isDataUri(stream.streamUrl))

        engine?.close()
        val wrong = provider("return { manifest: '${encode(mpd("PT5M0S", "https://cdn.example.com/"))}' };")
            .resolveStream(track(PluginContract.Quality.LOSSLESS, "d2"), null)
        assertTrue("a manifest of another length is refused", wrong is PluginHostResult.Failure)
    }

    @Test
    fun hlsAnswerIsCheckedByItsSegmentLengths() = runBlocking {
        val address = "http://127.0.0.1:${server.localPort}/song.m3u8"
        val answer = "return { url: '$address', mimeType: 'application/x-mpegURL', codec: 'aac' };"
        val fits = provider(answer).resolveStream(track(PluginContract.Quality.HIGH, "h1"), null)
        assertTrue("a 200 s playlist fits a 200 s song", fits is PluginHostResult.Success)
        assertEquals(-1L, (fits as PluginHostResult.Success).value.audio?.contentLengthBytes)

        engine?.close()
        val longer = provider(answer).resolveStream(track(PluginContract.Quality.HIGH, "h2", durationMs = 260_000L), null)
        assertTrue("a 200 s playlist does not fit a 260 s song", longer is PluginHostResult.Failure)
    }

    private fun mpd(duration: String, base: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="$duration" minBufferTime="PT2S" profiles="urn:mpeg:dash:profile:isoff-main:2011">
          <Period id="0">
            <AdaptationSet id="0" contentType="audio" mimeType="audio/mp4" segmentAlignment="true">
              <Representation id="FLAC,44100,16" codecs="flac" bandwidth="900000" audioSamplingRate="44100">
                <SegmentTemplate timescale="44100" initialization="${base}init.mp4?token=a&amp;b=c" media="${base}seg${'$'}Number${'$'}.mp4?token=a" startNumber="1">
                  <SegmentTimeline><S d="176128" r="49"/></SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    private fun encode(text: String): String = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun provider(body: String): OrpheonProvider {
        val id = "test.formats.p${System.nanoTime()}"
        val directory = File(folder, id).apply { mkdirs() }
        File(directory, "main.js").writeText("myspoti.provide('audio-source', function (input) { $body });")
        val manifest = OrpheonManifest.parse(
            """
            {"id":"$id","name":"Formats","version":"1.0.0","main":"main.js",
             "actions":[{"name":"audio.source"},{"name":"network","hosts":["127.0.0.1"]}]}
            """.trimIndent(),
        )!!
        val pkg = OrpheonPackage(manifest, directory)
        val created = OrpheonEngine(app, pkg, OrpheonSettingsStore(app))
        engine = created
        return OrpheonProvider(app, pkg, created)
    }

    private fun track(quality: String, id: String, durationMs: Long = 200_000L) = TrackDescriptor(
        spotishitTrackId = "spotify:track:$id",
        spotifyTrackId = id,
        isrc = "TEST00000002",
        title = "Song $id",
        artists = listOf("Artist"),
        album = "Album",
        durationMs = durationMs,
        uri = "spotify:track:$id",
        preferredQuality = quality,
    )
}
