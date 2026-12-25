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
package com.music.spotui.stream

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.extensions.SourceRules
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Downloads of songs that the phone holds in lossless already, because they were played. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CachedDownloadTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val monochrome = ProviderDefaults.MONOCHROME_ID
    private val youTube = ProviderDefaults.YOUTUBE_ID
    private val facade = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private val asked = CopyOnWriteArrayList<String>()
    private var previous: Any? = null
    private lateinit var cache: SimpleCache
    private lateinit var host: PluginHost

    @Before
    fun setUp() {
        cache = SimpleCache(File(context.cacheDir, "cached-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        synchronized(PlaybackCache) {
            previous = facade.get(PlaybackCache)
            facade.set(PlaybackCache, cache)
        }
        host = PluginHost(context, builtInProviders = listOf(source(monochrome), source(youTube)))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        ProviderBridge.install(PluginProviderBridge(host))
        setDownloadQuality(context, StreamQuality.LOSSLESS)
    }

    @After
    fun tearDown() {
        ProviderBridge.install(null)
        ReflectionHelpers.setField(SpotishitPlugins, "started", null)
        host.close()
        facade.set(PlaybackCache, previous)
        cache.release()
        getIndexedDownloadEntries(context).forEach { (song, _) -> removeDownload(context, song.id.toString()) }
        SourceRules.setBestQuality(context, false)
    }

    /** A source that has none of the songs. */
    private fun source(id: String) = object : BuiltInProvider {
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
            asked += id
            return PluginHostResult.Failure(
                PluginHostError.PluginReported(id, PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "")),
            )
        }
    }

    /** A song that was played from [provider] in [container] and is complete in the cache. */
    private fun played(name: String, provider: String, container: String): SongsModel {
        val id = name.padEnd(22, 'x')
        val key = PlaybackCache.extensionKey(provider, PluginContract.Quality.LOSSLESS, "spotify:track:$id", "asset")
        val bytes = "fLaC".toByteArray() + ByteArray(4_000)
        val hole = cache.startReadWrite(key, 0L, bytes.size.toLong())
        val file = cache.startFile(key, 0L, bytes.size.toLong())
        file.writeBytes(bytes)
        cache.commitFile(file, bytes.size.toLong())
        cache.releaseHoleSpan(hole)
        PlaybackCache.recordStreamMetadata(context, key, bytes.size.toLong(), null, "FLAC 16-bit", container)
        return SongsModel(name.hashCode(), name, "First", "Ada", "", "spotify:track:$id", durationMs = 180_000, spotifyTrackId = id)
    }

    private fun download(song: SongsModel): Boolean {
        var saved: Boolean? = null
        val done: (Boolean) -> Unit = { saved = it }
        ProviderBridge.current().download(context, song, done)
        val end = System.currentTimeMillis() + 15_000L
        while (saved == null && System.currentTimeMillis() < end) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        return saved == true
    }

    /** A song that had just played in lossless was asked for at every source and came from YouTube in the end. */
    @Test
    fun theLosslessCopyOfAPlayedSongIsSaved() {
        for (best in listOf(false, true)) {
            asked.clear()
            SourceRules.setBestQuality(context, best)
            val song = played("song$best", monochrome, "flac")
            assertEquals(true, download(song))
            assertEquals(monochrome, DownloadSources.get(context, song.url)?.providerId)
            // A search for the best quality asks whether a lossless source has a better file.
            assertEquals(if (best) listOf(monochrome) else emptyList(), asked)
        }
    }

    /** Copies of protected audio stay in the cache, and a compressed copy is not what was asked for. */
    @Test
    fun otherCopiesAreNotUsed() {
        assertEquals(false, download(played("protected", ProviderDefaults.NOTEBURNER_ID, "flac")))
        assertEquals(false, download(played("lossy", youTube, "webm")))
        assertEquals(listOf(monochrome, youTube, monochrome, youTube), asked)
    }
}
