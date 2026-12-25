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
package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks the best-quality download search (Find the best quality at Lossless): every lossless
 * source is asked and the best file is kept, the search ends early on the highest format, and
 * without a rank the first file found is used as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BestQualityDownloadTest {
    private val lossless = PluginContract.Quality.LOSSLESS
    private val first = ProviderDefaults.MONOCHROME_ID
    private val second = ProviderDefaults.ARCOD_ID
    private val backup = ProviderDefaults.DIRECT_ID
    private val asked = mutableListOf<String>()
    private val stopped = mutableListOf<String>()
    private lateinit var staging: File

    private val cd = AudioMetadata(mimeType = "audio/flac", bitDepth = 16, sampleRateHz = 44_100, lossless = true)
    private val hiRes96 = AudioMetadata(mimeType = "audio/flac", bitDepth = 24, sampleRateHz = 96_000, lossless = true)
    private val hiRes192 = AudioMetadata(mimeType = "audio/flac", bitDepth = 24, sampleRateHz = 192_000, lossless = true)
    private val mp3 = AudioMetadata(mimeType = "audio/mpeg", bitrateKbps = 320, sampleRateHz = 44_100)

    private val byFormat: suspend (DownloadOutcome) -> DownloadRank? = { outcome ->
        DownloadRank(AudioQualityRank.score(outcome.metadata), AudioQualityRank.isTop(outcome.metadata))
    }

    @Before
    fun setUp() {
        staging = Files.createTempDirectory("best-quality").toFile()
    }

    @After
    fun tearDown() {
        staging.deleteRecursively()
    }

    /** A source whose file has [bytes], which it says before it sends it. */
    private fun source(id: String, audio: AudioMetadata, bytes: Long = 0L) = object : BuiltInProvider {
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        override val defaultPriority = 0
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
            synchronized(asked) { asked += id }
            if (bytes > 0L) callback.onProgress(request.requestId, 1L, bytes)
            FileOutputStream(request.targetFd!!.fileDescriptor).apply {
                write(id.toByteArray())
                flush()
            }
            callback.onCompleted(request.requestId, audio)
            return PluginHostResult.Success(Unit)
        }

        override suspend fun cancelDownload(requestId: String) {
            synchronized(stopped) { stopped += id }
        }
    }

    private fun dispatcher(vararg sources: BuiltInProvider): PluginDispatcher {
        val catalog = PluginCatalog(FakePluginDiscoverySource(emptyList())).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage())
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.DOWNLOAD, sources.map { it.providerId }, lossless)
        }
        val conditions = FakeDeviceConditionsProvider()
        val binding = PluginBindingManager(
            connector = FakePluginServiceConnector(),
            trustStore = trust,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        return PluginDispatcher(
            registry = ProviderRegistry(catalog, trust, ordering, sources.toList()),
            bindingManager = binding,
            trustStore = trust,
            catalog = catalog,
            deviceConditionsProvider = conditions,
        )
    }

    private fun stagedFiles(): List<String> = staging.listFiles().orEmpty().map { it.readText() }.sorted()

    @Test
    fun keepsTheBestLosslessFileAndDoesNotAskCompressedSources() = runBlocking {
        val dispatcher = dispatcher(source(first, cd), source(second, hiRes96), source(backup, mp3))
        val outcome = dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless, rank = byFormat).getOrNull()
        assertEquals(second, outcome?.providerId)
        assertEquals(listOf(first, second), asked)
        // The 16-bit file was deleted; only the kept one is left.
        assertEquals(listOf(second), stagedFiles())
    }

    @Test
    fun anEarlierBetterFileIsKept() = runBlocking {
        val dispatcher = dispatcher(source(first, hiRes96), source(second, cd), source(backup, mp3))
        val outcome = dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless, rank = byFormat).getOrNull()
        assertEquals(first, outcome?.providerId)
        assertEquals(listOf(first, second), asked)
        assertEquals(listOf(first), stagedFiles())
    }

    @Test
    fun theHighestFormatEndsTheSearchAtOnce() = runBlocking {
        val dispatcher = dispatcher(source(first, hiRes192), source(second, hiRes96))
        val outcome = dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless, rank = byFormat).getOrNull()
        assertEquals(first, outcome?.providerId)
        assertEquals(listOf(first), asked)
    }

    /** Each lossless source sent its whole file, which took as many times the data and the requests. */
    @Test
    fun aFileThatIsTooSmallToBeBetterIsNotTransferred() = runBlocking {
        val bySize: suspend (DownloadOutcome) -> DownloadRank? = { byFormat(it)!!.copy(outweighsBytes = 1_150L) }
        val same = dispatcher(source(first, cd), source(second, cd, bytes = 1_010L))
        assertEquals(first, same.startDownload(TrackDescriptor("t1"), staging, lossless, rank = bySize).getOrNull()?.providerId)
        assertEquals(listOf(second), stopped)
        assertEquals(listOf(first), stagedFiles())

        val larger = dispatcher(source(first, cd), source(second, hiRes96, bytes = 2_000L))
        assertEquals(second, larger.startDownload(TrackDescriptor("t2"), staging, lossless, rank = bySize).getOrNull()?.providerId)
        assertEquals(listOf(second), stopped)
    }

    private fun earlier(audio: AudioMetadata) =
        DownloadOutcome("earlier", "played", File(staging, "earlier").apply { writeText("played") }, audio)

    @Test
    fun aFileThatThePhoneHoldsIsJudgedFirst() = runBlocking {
        val dispatcher = dispatcher(source(first, cd), source(second, hiRes96), source(backup, mp3))
        suspend fun search(audio: AudioMetadata) =
            dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless, rank = byFormat, earlier = earlier(audio)).getOrNull()?.providerId
        assertEquals("played", search(hiRes192))
        assertEquals("nothing better can come", emptyList<String>(), asked)
        assertEquals(second, search(cd))
        assertEquals(listOf(first, second), asked)
        assertEquals("the lesser files are gone", listOf(second), stagedFiles())
        val without = dispatcher(source(first, cd), source(backup, mp3))
        assertEquals("played", without.startDownload(TrackDescriptor("t1"), staging, lossless, rank = byFormat, earlier = earlier(hiRes96)).getOrNull()?.providerId)
    }

    @Test
    fun withoutARankTheFirstFileIsUsed() = runBlocking {
        val dispatcher = dispatcher(source(first, cd), source(second, hiRes192))
        val outcome = dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless).getOrNull()
        assertEquals(first, outcome?.providerId)
        assertEquals(listOf(first), asked)
        assertTrue(outcome?.stagingFile?.isFile == true)
    }
}
