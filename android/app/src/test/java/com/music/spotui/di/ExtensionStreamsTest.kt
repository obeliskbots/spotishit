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


package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.media.Media3StreamSource
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
 * Checks which address or stored copy starts a song of an extension without asking the extension,
 * and under which key a stream is stored.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionStreamsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val trackId = "4Do4JWdvKWwIAuR0e931Zb"
    private val query = "spotify:track:$trackId"
    private val song = SongsModel(7, "Song", "Album", "Artist", "", query, trackId, durationMs = 200_000)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val streams = ExtensionStreams(
        scope,
        songOf = { asked -> song.takeIf { asked == query } },
        isCurrentRequest = { _, _ -> true },
    )
    private val unread = Media3StreamSource(MediaItem.EMPTY, PlaceholderDataSource.FACTORY, null, null, 0L, seekable = true)
    private val instanceField = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private var previous: Any? = null
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        previous = instanceField.get(PlaybackCache)
        val folder = File(context.cacheDir, "extension-streams-${System.nanoTime()}")
        cache = SimpleCache(folder, NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        instanceField.set(PlaybackCache, cache)
    }

    @After
    fun tearDown() {
        scope.cancel()
        instanceField.set(PlaybackCache, previous)
        cache.release()
    }

    private fun address(name: String?, url: String = "https://example.invalid/a.flac", minutes: Long = 60) = StreamResult(
        transportType = PluginContract.TransportType.URL,
        streamUrl = url,
        seekable = true,
        expiresAtEpochMs = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes),
        audio = AudioMetadata(mimeType = "audio/flac"),
        extras = Bundle().apply { if (name != null) putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, name) },
    )

    private fun key(stream: StreamResult) = streams.pluginMediaKey(query, SOURCE, TIER, stream)

    private fun keep(stream: StreamResult) =
        streams.keepForReplay(context, key(stream)!!, query, song, SOURCE, TIER, stream, unread)

    private fun write(key: String, bytes: Int, whole: Boolean) {
        val hole = cache.startReadWrite(key, 0, bytes.toLong())
        val file = cache.startFile(key, 0, bytes.toLong())
        file.writeBytes(ByteArray(bytes))
        cache.commitFile(file, bytes.toLong())
        cache.releaseHoleSpan(hole)
        val length = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(length, if (whole) bytes.toLong() else bytes * 4L)
        cache.applyContentMetadataMutations(key, length)
    }

    @Test
    fun anAddressStartsTheSongOnlyWhileItsOpeningIsStored() {
        val stream = address("name")
        keep(stream)
        assertNull("nothing is stored", streams.recentPluginStream(context, query, SOURCE, TIER))

        write(key(stream)!!, 128 * 1024, whole = false)

        assertEquals(stream.streamUrl, streams.recentPluginStream(context, query, SOURCE, TIER)?.streamUrl)
        assertNull("only a part is stored", streams.recentPluginStream(context, query, SOURCE, TIER, completeOnly = true))
        assertNull("another quality", streams.recentPluginStream(context, query, SOURCE, "HIGH"))
    }

    /** The shortest of five times until the extension is asked for the rest of a song that the cache holds in part. */
    private fun askedAfterMs(midway: Boolean): Long {
        val stored = checkNotNull(streams.recentPluginStream(context, query, SOURCE, TIER))
        return (1..5).minOf {
            val asked = CompletableFuture<Long>()
            val asking = ExtensionStreams(scope, songOf = { song }, isCurrentRequest = { _, _ -> asked.complete(System.nanoTime()); false })
            val started = System.nanoTime()
            asking.pluginUpstream(context, query, song, SOURCE, TIER, stored, unread, token = 1L, midway = midway)
            (asked.get(10, TimeUnit.SECONDS) - started) / 1_000_000L
        }
    }

    @Test
    fun aSongThatStartsMidwayAsksForItsRestAtOnce() {
        val name = PlaybackCache.externalAssetKey(SOURCE, TIER, trackId)
        write(PlaybackCache.extensionKey(SOURCE, TIER, query, name), 200 * 1024, whole = false)
        val later = DeferredStreamDataSource.DEFAULT_EARLY_DELAY_MS
        assertTrue("the opening is read first", askedAfterMs(midway = false) >= later)
        assertTrue("the opening does not help", askedAfterMs(midway = true) < later)
    }

    @Test
    fun anAddressAboutToEndGivesWayToTheStoredCopy() {
        val stream = address("name", minutes = 0)
        keep(stream)
        write(key(stream)!!, 1024 * 1024, whole = false)
        PlaybackCache.recordStreamMetadata(context, key(stream)!!, 4L * 1024 * 1024, "audio/flac", "FLAC", "flac", false)

        val start = streams.recentPluginStream(context, query, SOURCE, TIER)

        assertNotNull(start)
        assertEquals(true, DeferredStreamDataSource.isPlaceholder(start!!.streamUrl))
        assertEquals("the stored part and the rest have one key", key(stream), key(start))
    }

    @Test
    fun aForgottenAddressIsNotUsedAgain() {
        val stream = address(null)
        keep(stream)
        write(key(stream)!!, 128 * 1024, whole = true)
        assertEquals(stream.streamUrl, streams.recentPluginStream(context, query, SOURCE, TIER)?.streamUrl)

        streams.forgetAddresses("another key")
        assertEquals(stream.streamUrl, streams.recentPluginStream(context, query, SOURCE, TIER)?.streamUrl)

        streams.forgetAddresses(key(stream)!!)
        assertEquals(true, DeferredStreamDataSource.isPlaceholder(streams.recentPluginStream(context, query, SOURCE, TIER)?.streamUrl))
    }

    @Test
    fun streamsOfManyFilesHaveNoKey() {
        assertNull(key(address("name", url = "https://example.invalid/list.m3u8")))
        assertNull(key(address("name", url = "data:application/dash+xml;base64,AA==")))
        assertEquals("extension|$SOURCE|$TIER|$query|name", key(address("name")))
    }

    @Test
    fun aPipeHasAKeyOnlyWhenItsExtensionNamesTheFile() {
        val named = StreamResult(transportType = PluginContract.TransportType.PIPE_FD, seekable = false, extras = address("name").extras)
        val unnamed = StreamResult(transportType = PluginContract.TransportType.PIPE_FD, seekable = false)
        assertNotNull(key(named))
        assertNull(key(unnamed))
    }

    private companion object {
        const val SOURCE = "test.source"
        const val TIER = "LOSSLESS"
    }
}
