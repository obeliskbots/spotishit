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
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.ExtensionStreams
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.media.Media3StreamSource
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Checks how an Orpheon provider treats a script that finds nothing after one of its servers did
 * not answer: the answer is a network failure rather than a catalog miss, so the song is not
 * skipped for days, and a song pinned to the extension is asked once more.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonUncertainMissTest {

    private lateinit var app: Application
    private lateinit var folder: File
    private lateinit var audioServer: ServerSocket
    private val engines = mutableListOf<OrpheonEngine>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        folder = Files.createTempDirectory("orpheon-uncertain").toFile()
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
        ReflectionHelpers.setField(OrpheonRuntime, "providers", emptyMap<String, OrpheonProvider>())
        engines.forEach { runCatching { it.close() } }
        audioServer.close()
        folder.deleteRecursively()
    }

    @Test
    fun emptyAnswerAfterAnUnansweredRequestIsNotACatalogMiss() = runBlocking {
        val provider = provider(answerOnSecondCall = false)
        val track = track("u1")
        val result = provider.resolveStream(track, null)
        assertTrue(result is PluginHostResult.Failure)
        val error = ((result as PluginHostResult.Failure).error as PluginHostError.PluginReported).pluginError
        assertEquals(PluginContract.ErrorCode.ERROR_NETWORK, error.code)
        assertFalse("the song is not remembered as missing", provider.isCatalogMiss(track))
    }

    @Test
    fun songPinnedToTheExtensionIsAskedAgainAfterAnUnansweredRequest() = runBlocking {
        val provider = provider(answerOnSecondCall = true)
        val result = provider.resolveStream(track("u2").copy(pinned = true), null)
        assertTrue("the second answer plays", result is PluginHostResult.Success)
    }

    @Test
    fun emptyAnswerWithEveryRequestAnsweredIsACatalogMiss() = runBlocking {
        val provider = provider(answerOnSecondCall = false, slowFirst = false)
        val track = track("u3")
        val result = provider.resolveStream(track, null)
        val error = ((result as PluginHostResult.Failure).error as PluginHostError.PluginReported).pluginError
        assertEquals(PluginContract.ErrorCode.ERROR_NOT_FOUND, error.code)
        assertTrue(provider.isCatalogMiss(track))
    }

    @Test
    fun emptyAnswerAfterAServerFailedIsNotACatalogMiss() = runBlocking {
        for (status in listOf(500, 503, 429)) {
            val provider = provider(answerOnSecondCall = false).answering(status)
            val track = track("u$status")
            assertEquals("$status", PluginContract.ErrorCode.ERROR_NETWORK, codeOf(provider.resolveStream(track, null)))
            assertFalse("$status: the song is not remembered as missing", provider.isCatalogMiss(track))
        }
        val provider = provider(answerOnSecondCall = false).answering(404)
        assertEquals("a server that says there is none", PluginContract.ErrorCode.ERROR_NOT_FOUND, codeOf(provider.resolveStream(track("u404"), null)))
    }

    /** An extension that rests after failures says nothing about the songs it is not asked for. */
    @Test
    fun aRestingExtensionDoesNotCallASongMissing() = runBlocking {
        val provider = provider(answerOnSecondCall = false, fails = true)
        repeat(OrpheonProvider.CIRCUIT_BREAKER_THRESHOLD) { provider.resolveStream(track("r$it"), null) }
        assertTrue("it rests", provider.isPaused())
        val track = track("asked meanwhile")
        assertEquals(PluginContract.ErrorCode.ERROR_NETWORK, codeOf(provider.resolveStream(track, null)))
        assertFalse(provider.isCatalogMiss(track))

        provider.retryNow()
        assertFalse("the song that waits is asked for at once", provider.isPaused())
        provider.resolveStream(track("r0"), null)
        assertTrue("another failure lets it rest again", provider.isPaused())
    }

    /** The stored part of a stream has ended, and the extension is asked for the rest of it. */
    @Test
    fun theRestOfAStreamIsNotGivenUpWhileTheServerFails() {
        assertFalse("an interruption", DeferredStreamDataSource.isSourceUnavailable(restOfAStream(status = 503)))
        assertTrue("the extension has no stream", DeferredStreamDataSource.isSourceUnavailable(restOfAStream(status = 404)))
    }

    /** How reading on fails when the server of the extension answers with [status]. */
    private fun restOfAStream(status: Int): Throwable? {
        val song = SongsModel(status, "Song", "Album", "Artist", "", "spotify:track:rest$status", durationMs = 200_000)
        val provider = provider(answerOnSecondCall = false, everyCall = true).answering(status)
        ReflectionHelpers.setField(OrpheonRuntime, "providers", mapOf(provider.providerId to provider))
        val stored = StreamResult(
            transportType = PluginContract.TransportType.URL,
            streamUrl = "https://${DeferredStreamDataSource.PLACEHOLDER_HOST}/song",
            seekable = true,
        )
        val unread = Media3StreamSource(MediaItem.EMPTY, PlaceholderDataSource.FACTORY, null, null, 0L, seekable = true)
        val rest = ExtensionStreams(CoroutineScope(Dispatchers.Default), songOf = { song }, isCurrentRequest = { _, _ -> true })
            .pluginUpstream(app, song.url, song, provider.providerId, PluginContract.Quality.HIGH, stored, unread, cacheReliable = false)
            .createDataSource()
        return runCatching { rest.open(DataSpec(Uri.parse(stored.streamUrl), 65_536L, C.LENGTH_UNSET.toLong())) }.exceptionOrNull()
    }

    private fun codeOf(result: PluginHostResult<*>): Int =
        ((result as PluginHostResult.Failure).error as PluginHostError.PluginReported).pluginError.code

    /** Lets every request of the script be answered with [status]. */
    private fun OrpheonProvider.answering(status: Int): OrpheonProvider = apply {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("answer")
                .body("{}".toResponseBody()).build()
        }.build()
        OrpheonEngine::class.java.getDeclaredField("httpClient").apply { isAccessible = true }.set(engines.last(), client)
    }

    /**
     * A provider whose script first asks a host that cannot resolve (when [slowFirst]), as if its
     * server did not answer, and then answers nothing. With [answerOnSecondCall] its next call
     * answers with the local audio server. With [everyCall] each call asks the first host again and
     * answers nothing. A script that [fails] ends every call with an error.
     */
    private fun provider(
        answerOnSecondCall: Boolean,
        slowFirst: Boolean = true,
        fails: Boolean = false,
        everyCall: Boolean = false,
    ): OrpheonProvider {
        val id = "test.uncertain.p${System.nanoTime()}"
        val directory = File(folder, id).apply { mkdirs() }
        val silent = "https://unanswered.invalid/probe.flac"
        val audio = "http://127.0.0.1:${audioServer.localPort}/a.m4a"
        File(directory, "main.js").writeText(
            """
            var calls = 0;
            myspoti.provide('audio-source', function (input) {
              calls++;
              if ($fails) throw new Error('the service failed');
              if (calls === 1 || $everyCall) {
                // Scripts may not reach local addresses, so the unanswered request goes to a
                // reserved name that never resolves.
                if ($slowFirst) {
                  try { myspoti.http.get('$silent', { timeout: 1000 }); } catch (e) {}
                }
                return null;
              }
              if (!$answerOnSecondCall) return null;
              return { url: '$audio', codec: 'aac', mimeType: 'audio/mp4', durationMs: input.durationMs };
            });
            """.trimIndent(),
        )
        val manifest = OrpheonManifest.parse(
            """
            {"id":"$id","name":"Uncertain","version":"1.0.0","main":"main.js",
             "actions":[{"name":"audio.source"},{"name":"network","hosts":["127.0.0.1","unanswered.invalid"]}]}
            """.trimIndent(),
        )!!
        val pkg = OrpheonPackage(manifest, directory)
        val created = OrpheonEngine(app, pkg, OrpheonSettingsStore(app)).also { engines += it }
        return OrpheonProvider(app, pkg, created)
    }

    private fun track(id: String) = TrackDescriptor(
        spotishitTrackId = "spotify:track:$id",
        spotifyTrackId = id,
        isrc = "TEST00000002",
        title = "Song $id",
        artists = listOf("Artist"),
        album = "Album",
        durationMs = 200_000L,
        uri = "spotify:track:$id",
        preferredQuality = PluginContract.Quality.HIGH,
    )
}
