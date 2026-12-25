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
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Checks what an Orpheon provider does with a script that answers with another recording: it reads
 * the script's own note about the answer, asks again so that the script can use its next server,
 * and leaves the song to the next source when no server has the recording.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonOtherRecordingTest {

    private lateinit var app: Application
    private lateinit var folder: File
    private lateinit var audioServer: ServerSocket
    private val engines = mutableListOf<OrpheonEngine>()

    private val cover = "{provider:'NetEase Lossless', matchedTrack:'NewJeans, DanielleMarsh - How Sweet [How Sweet]', isrcMatched:true}"
    private val original = "{provider:'Second Server', matchedTrack:'NewJeans - How Sweet', isrcMatched:false}"

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        folder = Files.createTempDirectory("orpheon-recording").toFile()
        val body = ByteArray(64 * 1024).also { bytes ->
            "\u0000\u0000\u0000\u001cftypisom".toByteArray(Charsets.ISO_8859_1).copyInto(bytes)
        }
        audioServer = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!audioServer.isClosed) {
                val socket = runCatching { audioServer.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val head = "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: audio/mp4\r\n" +
                        "Content-Range: bytes 0-${body.size - 1}/${body.size}\r\n" +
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
        engines.forEach { runCatching { it.close() } }
        audioServer.close()
        folder.deleteRecursively()
    }

    @Test
    fun theNextServerIsAskedAfterAnotherRecording() = runBlocking {
        val result = provider(cover, original).resolveStream(track, null)
        assertTrue(servedUrl(result).endsWith("/1"))
    }

    @Test
    fun aBackgroundLookupReachesTheNextServerToo() = runBlocking {
        val stream = provider(cover, original).warmStream(track)
        assertTrue(stream?.streamUrl.orEmpty().endsWith("/1"))
    }

    @Test
    fun aSongOnlyCarriedAsAnotherRecordingIsLeftToTheNextSource() = runBlocking {
        val provider = provider(cover)
        val result = provider.resolveStream(track, null)
        val error = ((result as PluginHostResult.Failure).error as PluginHostError.PluginReported).pluginError
        assertEquals(PluginContract.ErrorCode.ERROR_NOT_FOUND, error.code)
        assertTrue(provider.isCatalogMiss(track))
    }

    @Test
    fun aSongPinnedToTheExtensionPlaysWhatItOffers() = runBlocking {
        val result = provider(cover).resolveStream(track.copy(pinned = true), null)
        assertTrue(servedUrl(result).endsWith("/0"))
    }

    @Test
    fun streamsAcceptedUnderOlderRulesAreNotRestored() {
        val id = "test.recording.saved"
        val key = "$id|${track.spotifyTrackId}|cd"
        val entry = """{"key":"$key","url":"https://example.invalid/a.flac","expiresAtMs":${System.currentTimeMillis() + 3_000_000L}}"""
        val file = File(app.cacheDir, "orpheon-verified-$id.json")
        file.writeText("""{"entries":[$entry]}""")
        assertNull(provider(original, id = id).cachedStream(track))
        file.writeText("""{"entries":[$entry],"streamRules":${OrpheonProvider.STREAM_RULES_VERSION}}""")
        assertNotNull(provider(original, id = id).cachedStream(track))
    }

    @Test
    fun onlyANoteAboutThisAnswerCounts() {
        fun mismatch(note: String, at: Long = 1_000_000L) =
            OrpheonMatchNote.mismatch(track, JSONObject(note).put("at", at), calledAtMs = 1_000_000L)
        assertNotNull(mismatch(cover))
        assertNotNull(mismatch("{provider:'JioSaavn', matchedTrack:'Karaoke Band - How Sweet (Karaoke)', isrcMatched:false}"))
        assertNull("from an earlier play", mismatch(cover, at = 1_000_000L - 120_000L))
        assertNull(mismatch(original))
        assertNull("an equal ISRC settles it", mismatch("{provider:'Tidal', matchedTrack:'뉴진스 - How Sweet (Live)', isrcMatched:true}"))
        assertNull("a provider that notes no title", mismatch("{provider:'Qobuz Proxy', matchedTrack:'', isrcMatched:true}"))
        assertNull(OrpheonMatchNote.mismatch(track, null, 0L))
    }

    private fun servedUrl(result: PluginHostResult<StreamResult>): String =
        (result as PluginHostResult.Success).value.streamUrl.orEmpty()

    /**
     * A provider whose script holds one server per entry of [notes]. Like the packages it stands
     * for, it answers from the first server, notes what it found there, and leaves out the server
     * it last answered with when a song is asked for again as a tap.
     */
    private fun provider(vararg notes: String, id: String = "test.recording.p${System.nanoTime()}"): OrpheonProvider {
        val directory = File(folder, id).apply { mkdirs() }
        val audio = "http://127.0.0.1:${audioServer.localPort}/"
        File(directory, "main.js").writeText(
            """
            var notes = [${notes.joinToString()}];
            var served = -1;
            myspoti.provide('audio-source', function (input) {
              var pick = -1;
              for (var i = 0; i < notes.length && pick < 0; i++) if (input.ahead || i !== served) pick = i;
              if (pick < 0) return { outcome: 'not-found' };
              if (!input.ahead) served = pick;
              var book = myspoti.storage.get('cache.trackinfo') || {};
              book[input.uri] = notes[pick];
              book[input.uri].at = Date.now();
              myspoti.storage.set('cache.trackinfo', book);
              return { url: '$audio' + pick, codec: 'aac', mimeType: 'audio/mp4', durationMs: input.durationMs };
            });
            """.trimIndent(),
        )
        val manifest = OrpheonManifest.parse(
            """
            {"id":"$id","name":"Recording","version":"1.0.0","main":"main.js",
             "actions":[{"name":"audio.source"},{"name":"network","hosts":["127.0.0.1"]}]}
            """.trimIndent(),
        )!!
        val pkg = OrpheonPackage(manifest, directory)
        val created = OrpheonEngine(app, pkg, OrpheonSettingsStore(app)).also { engines += it }
        return OrpheonProvider(app, pkg, created)
    }

    private val track = TrackDescriptor(
        spotishitTrackId = "spotify:track:38tXZcL1gZRfbqfOG0VMTH",
        spotifyTrackId = "38tXZcL1gZRfbqfOG0VMTH",
        isrc = "USA2P2420651",
        title = "How Sweet",
        artists = listOf("NewJeans"),
        album = "How Sweet",
        durationMs = 219_000L,
        uri = "spotify:track:38tXZcL1gZRfbqfOG0VMTH",
        preferredQuality = PluginContract.Quality.HIGH,
    )
}
