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
package com.music.spotui.plugin.host.media

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class HostIntroCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun evictsLeastRecentlyUsedEntriesToStayWithinBudget() {
        var now = 1_000L
        val cache = HostIntroCache(
            cacheDir = tempFolder.newFolder("intros"),
            maxBytes = 4_000L,
            maxEntryBytes = 4_000L,
            clockMs = { now },
        )
        val payloadA = ByteArray(1_600) { 1 }
        val payloadB = ByteArray(1_600) { 2 }
        val payloadC = ByteArray(1_600) { 3 }

        cache.put("track-a", payloadA, "plugin.yt")
        now += 100L
        cache.put("track-b", payloadB, "plugin.yt")
        now += 100L
        // Touch track-a so track-b becomes LRU.
        assertNotNull(cache.lookup("track-a", "plugin.yt"))
        now += 100L
        cache.put("track-c", payloadC, "plugin.yt")

        assertTrue(cache.totalBytes() <= 4_000L)
        assertNotNull(cache.lookup("track-a", "plugin.yt"))
        assertNull(cache.lookup("track-b", "plugin.yt"))
        assertNotNull(cache.lookup("track-c", "plugin.yt"))
    }

    @Test
    fun streamBridgeReadsIntroPrefixFromHostIntroCacheWhenCacheKeyMatches() {
        val cache = HostIntroCache(cacheDir = tempFolder.newFolder("bridge-intros"))
        val prefixBytes = ByteArray(1_536) { index -> (index % 97).toByte() }
        cache.put("yt|t-99|HIGH", prefixBytes, "com.music.spotui.plugin.youtube")

        val stream = StreamResult(
            status = PluginContract.StreamStatus.OK,
            transportType = PluginContract.TransportType.URL,
            streamUrl = "https://example.invalid/audio.webm",
            audio = AudioMetadata(mimeType = "audio/webm", contentLengthBytes = 8192L),
        ).apply {
            extras.putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, "yt|t-99|HIGH")
        }

        val bridged = PluginStreamBridge(introCache = cache).bridge(
            pluginId = "com.music.spotui.plugin.youtube",
            streamResult = stream,
            title = "Test",
            artist = "Artist",
        )
        assertTrue(bridged is PluginHostResult.Success)
        val sourceBundle = (bridged as PluginHostResult.Success).value
        assertEquals("yt|t-99|HIGH", sourceBundle.cacheKey)

        // Probe first 1536 bytes through IntroPrefixDataSource using DataSpec within prefix (never opens HTTP).
        val ds = sourceBundle.dataSourceFactory.createDataSource()
        val collected = ByteArrayOutputStream()
        val buf = ByteArray(512)
        try {
            ds.open(DataSpec(Uri.parse("https://example.invalid/audio.webm"), 0, prefixBytes.size.toLong()))
            while (true) {
                val read = ds.read(buf, 0, buf.size)
                if (read <= 0) break
                collected.write(buf, 0, read)
            }
        } finally {
            ds.close()
            sourceBundle.close()
        }
        assertArrayEquals(prefixBytes, collected.toByteArray())
        // Avoid unused import warning in case ByteArrayDataSource isn't referenced directly.
        assertNotNull(ByteArrayDataSource(prefixBytes))
    }
}
