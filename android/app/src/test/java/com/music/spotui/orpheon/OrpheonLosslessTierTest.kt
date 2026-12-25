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
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that an Orpheon provider asked for a lossless tier does not hand a lossy stream to the
 * host, so the host asks its next source, while the same stream is accepted for the 320 kbps tier.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonLosslessTierTest {

    private lateinit var app: Application
    private lateinit var folder: File
    private lateinit var server: ServerSocket
    private var engine: OrpheonEngine? = null
    private val fileRequests = AtomicInteger()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        folder = Files.createTempDirectory("orpheon-tier").toFile()
        // A local file server that answers every range request with the start of an MP4 file.
        val body = ByteArray(64 * 1024).also { bytes ->
            "\u0000\u0000\u0000\u001cftypisom".toByteArray(Charsets.ISO_8859_1).copyInto(bytes)
        }
        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                fileRequests.incrementAndGet()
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
        engine?.close()
        server.close()
        folder.deleteRecursively()
    }

    @Test
    fun lossyAnswerIsLeftOutForLosslessTiersAndKeptForTheHighTier() = runBlocking {
        val provider = provider()
        val lossless = provider.resolveStream(track(PluginContract.Quality.LOSSLESS, "t1"), null)
        assertTrue("a lossy answer is not a lossless stream", lossless is PluginHostResult.Failure)
        val error = ((lossless as PluginHostResult.Failure).error as PluginHostError.PluginReported).pluginError
        assertEquals(PluginContract.ErrorCode.ERROR_NOT_FOUND, error.code)
        assertEquals("the file of an answer that states a lossy format is not read", 0, fileRequests.get())

        val high = provider.resolveStream(track(PluginContract.Quality.HIGH, "t2"), null)
        assertTrue("the 320 kbps tier accepts a lossy stream", high is PluginHostResult.Success)
        assertEquals(false, (high as PluginHostResult.Success).value.audio?.lossless)
    }

    @Test
    fun songPinnedToTheExtensionTakesItsLossyAnswerAtALosslessTier() = runBlocking {
        val provider = provider()
        val pinned = provider.resolveStream(track(PluginContract.Quality.LOSSLESS, "t3").copy(pinned = true), null)
        assertTrue("a pinned song plays what its extension offers", pinned is PluginHostResult.Success)
    }

    private fun provider(): OrpheonProvider {
        val id = "test.tier.p${System.nanoTime()}"
        val directory = File(folder, id).apply { mkdirs() }
        val address = "http://127.0.0.1:${server.localPort}/a.m4a"
        File(directory, "main.js").writeText(
            """
            myspoti.provide('audio-source', function (input) {
              return { url: '$address', codec: 'aac', mimeType: 'audio/mp4', durationMs: input.durationMs };
            });
            """.trimIndent(),
        )
        val manifest = OrpheonManifest.parse(
            """
            {"id":"$id","name":"Tier","version":"1.0.0","main":"main.js",
             "actions":[{"name":"audio.source"},{"name":"network","hosts":["127.0.0.1"]}]}
            """.trimIndent(),
        )!!
        val pkg = OrpheonPackage(manifest, directory)
        val created = OrpheonEngine(app, pkg, OrpheonSettingsStore(app))
        engine = created
        return OrpheonProvider(app, pkg, created)
    }

    private fun track(quality: String, id: String) = TrackDescriptor(
        spotishitTrackId = "spotify:track:$id",
        spotifyTrackId = id,
        isrc = "TEST00000001",
        title = "Song $id",
        artists = listOf("Artist"),
        album = "Album",
        durationMs = 200_000L,
        uri = "spotify:track:$id",
        preferredQuality = quality,
    )
}
