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

package com.music.spotui.downloads

import android.app.Application
import android.content.Context
import android.os.Looper
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.drive.online
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.ProviderBridge
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Runs [work] while every playlist that is read holds the Spotify tracks [ids], in this order. */
internal fun <T> withPlaylist(context: Context, ids: List<String>, work: () -> T): T {
    val token = SpotifyTokenProvider.tokenSource
    val hooks = Spotify.hooks
    SpotifyTokenProvider.tokenSource = { _, _ -> Result.success(SpotifyInternalToken("token", System.currentTimeMillis() + 3_600_000L)) }
    SpotifySession.changeSession(context, "cookie-playlist-${System.nanoTime()}", "")
    HomeCache.clear(context)
    Spotify.hooks = object : SpotifyHooks {
        override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject {
            if (operationName != "fetchPlaylist") throw java.io.IOException("not part of the test: $operationName")
            val rows = if ((variables["offset"]?.jsonPrimitive?.int ?: 0) > 0) emptyList() else ids.mapIndexed { row, id ->
                """{"uid":"u$row","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:$id","name":"Song $id","trackDuration":{"totalMilliseconds":180000}}}}"""
            }
            return Json.parseToJsonElement("""{"data":{"playlistV2":{"content":{"totalCount":${ids.size},"items":[${rows.joinToString(",")}]}}}}""").jsonObject
        }
    }
    try {
        return work()
    } finally {
        Spotify.hooks = hooks
        SpotifyTokenProvider.tokenSource = token
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
    }
}

/** A playlist that holds a song twice, kept on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeptDuplicateTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private object Source : BuiltInProvider {
        override val providerId = ProviderDefaults.QOBUZ_ID
        override val displayName = "Source"
        override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
            FileOutputStream(request.targetFd!!.fileDescriptor).apply { write("fLaC".toByteArray() + ByteArray(200_000) { (it * 31).toByte() }) }.flush()
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/flac", codec = "flac", container = "flac", bitDepth = 16, sampleRateHz = 44_100, lossless = true))
            return PluginHostResult.Success(Unit)
        }
    }

    @Test
    fun aListThatHoldsASongTwiceIsCompleteAtOnce() {
        online(context)
        val host = PluginHost(context, builtInProviders = listOf(Source))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        ProviderBridge.install(PluginProviderBridge(host))
        KeptDownloads.setWifiOnly(context, false)
        KeptDownloads.keep(context, KeptDownloads.PLAYLIST, "twice", "Twice", "")
        try {
            val ids = listOf("a", "b", "a").map { it.repeat(22) }
            val report = withPlaylist(context, ids) {
                val pass = CoroutineScope(Dispatchers.IO).async { KeptDownloadSync.sync(context) }
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                while (!pass.isCompleted && System.nanoTime() < until) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertTrue("the pass ends", pass.isCompleted)
                runBlocking { pass.await() }
            }
            assertEquals(KeptSyncReport(lists = 1, added = 2, failed = 0, waiting = 0, stopped = false), report)
            val list = KeptDownloads.find(context, KeptDownloads.PLAYLIST, "twice")!!
            assertEquals("songs saved of all", 3 to 3, list.saved to list.total)
        } finally {
            KeptDownloads.forget(context, KeptDownloads.PLAYLIST, "twice")
            getIndexedDownloadEntries(context).forEach { (song, _) -> removeDownload(context, song.id.toString()) }
            ProviderBridge.install(null)
            ReflectionHelpers.setField(SpotishitPlugins, "started", null)
            host.close()
        }
    }
}
