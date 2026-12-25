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
package com.music.spotui.drive

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Songs that are kept on the phone from their copies in Drive before they play. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DriveKeepingTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val track = "4uLU6hMCjMI75M1A2tKUQC"
    private val content = ByteArray(300_000) { (it * 31 / 7).toByte() }
    private val server = ServerSocket(0)
    private lateinit var cache: SimpleCache

    private val copy = DriveCopy(
        file = "file",
        name = PlaybackCache.nameOf(PlaybackCache.extensionKey(ProviderDefaults.YOUTUBE_ID, "HIGH", "spotify:track:$track", "drive-a"))!!,
        song = DriveCopies.song(track, "Song", "Ada", "First", "", 180_000, explicit = false),
        bytes = content.size.toLong(), container = "m4a", quality = "128 kbps", waitedMs = 0L, sentAt = 1_000L,
    )

    @Before
    fun setUp() {
        cache = SimpleCache(File(context.cacheDir, "kept-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        ReflectionHelpers.setField(PlaybackCache, "facade", cache)
        ReflectionHelpers.setField(PlaybackCache, "appContext", context)
        DriveStore.resetForTest()
        DriveSongs.forget(context)
        DriveStore.update(context) { it.copy(connected = true) }
        DriveCopies.add(context, copy)
        online(context)
        serve()
    }

    @After
    fun tearDown() {
        server.close()
        for (name in listOf("facade", "appContext")) ReflectionHelpers.setField(PlaybackCache, name, null)
        for (name in listOf("requests", "token")) ReflectionHelpers.setField(Drive, name, null)
        cache.release()
    }

    /** Drive as it answers a request for the song: with the part that the request names. */
    private fun serve() {
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    val range = generateSequence { request.readLine()?.takeIf(String::isNotEmpty) }
                        .firstOrNull { it.startsWith("Range:", ignoreCase = true) }
                    val (from, to) = Regex("(\\d+)-(\\d*)").find(range.orEmpty())?.destructured?.let { (first, last) ->
                        first.toInt() to (last.toIntOrNull()?.plus(1) ?: content.size)
                    } ?: (0 to content.size)
                    val head = "HTTP/1.1 206 Partial Content\r\nContent-Length: ${to - from}\r\n" +
                        "Content-Range: bytes $from-${to - 1}/${content.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().apply { write(head.toByteArray()); write(content, from, to - from); flush() }
                }
            }
        }
        ReflectionHelpers.setField(Drive, "requests", DriveApi({ "token" }, "http://127.0.0.1:${server.localPort}/".toHttpUrl()))
        ReflectionHelpers.setField(Drive, "token", "token")
        ReflectionHelpers.setField(Drive, "tokenAt", System.currentTimeMillis())
    }

    @Test
    fun aSongKeptAheadHasTheStorageLimitChecked() {
        val scheduled = ReflectionHelpers.getField<AtomicBoolean>(PlaybackCache, "sweepScheduled")
        scheduled.set(false)
        assertTrue(DriveStreams.keepAhead(context, copy, 0L) { false })
        assertEquals(copy.bytes, PlaybackCache.cachedPrefixBytes(context, copy.name.key))
        assertTrue("the limit was not checked after a copy", scheduled.get())
    }
}
