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
package com.music.spotui.cache

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStore
import com.music.spotui.drive.online
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Checks from which source a song is cached ahead and what is done with streams that cannot be kept. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrefetchSourcesTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private val asked = ArrayList<String>()
    private val opened = ArrayList<ParcelFileDescriptor>()
    private lateinit var cache: SimpleCache
    private var host: PluginHost? = null

    private val queue = PrefetchQueue({ app }, { _, _ -> }, { _, _ -> })
    private val writes = CacheWrites()
    private val copies = SongCopies(queue, ListenerTurn(), writes)

    @Before
    fun setUp() {
        cache = SimpleCache(File(app.cacheDir, "sources-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
        ReflectionHelpers.setField(PlaybackCache, "facade", cache)
        ReflectionHelpers.setField(PlaybackCache, "appContext", app)
        ExtensionPacing.resetForTest()
        StreamKeeping.resetForTest()
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setField(PlaybackCache, "facade", null)
        ReflectionHelpers.setField(PlaybackCache, "appContext", null)
        ReflectionHelpers.setField(SpotishitPlugins, "started", null)
        cache.release()
        host?.close()
        opened.forEach { runCatching { it.close() } }
    }

    /** A source that gives [stream], or does not have the song when that is null. */
    private fun source(id: String, stream: (() -> StreamResult)?) = object : BuiltInProvider {
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.MATCH, ProviderCapability.STREAM)
        override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> {
            asked += id
            if (stream != null) return PluginHostResult.Success(MatchResult(matched = true, matchedTitle = track.title, matchedDurationMs = track.durationMs))
            return PluginHostResult.Failure(PluginHostError.PluginReported(id, PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND)))
        }
        override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?) = PluginHostResult.Success(stream!!())
    }

    /** Starts the host with [sources] in this order. */
    private fun play(vararg sources: BuiltInProvider) {
        host = PluginHost(app, builtInProviders = sources.toList()).also {
            it.orderingStore.setProviderOrder(ProviderCapability.STREAM, sources.map(BuiltInProvider::providerId) + "direct")
            ReflectionHelpers.setField(SpotishitPlugins, "started", it)
        }
    }

    private fun file(bytes: Int = 400_000) = File.createTempFile("audio", ".m4a", app.cacheDir).apply { writeBytes(ByteArray(bytes) { it.toByte() }) }

    private fun open(): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(), ParcelFileDescriptor.MODE_READ_ONLY).also { opened += it }

    private fun stream(transport: Int, seekable: Boolean = true) =
        StreamResult(transportType = transport, seekable = seekable, streamFd = open(), introPrefixFd = open(), audio = AudioMetadata(mimeType = "audio/mp4"))

    private val seekable = { stream(PluginContract.TransportType.SEEKABLE_FD) }
    private val song = "wanted".padEnd(22, 'x').let { SongsModel(1, "Wanted", "Album", "Artist", "", "spotify:track:$it", it, durationMs = 180_000) }
    private val job = PrefetchJob(song, Tier.NEXT, wholeSong = true, batch = 1L, index = 0)

    private fun copyWhole() {
        // The job takes its place among the waiting ones, or the search for another source ends early.
        ReflectionHelpers.getField<MutableMap<Any, Any>>(queue, "pending")[job.key] = job
        copies.copy(app, job, RouteSearch(app, song, job.tier).find()!!, WHOLE_SONG)
    }

    @Test
    fun theNextSourceIsAskedWhenOneDoesNotHaveTheSong() {
        play(source("one", null), source("two", null), source("three", seekable), source("four", seekable))
        copyWhole()
        assertEquals(listOf("one", "two", "three"), asked)
        assertTrue(cache.keys.single().startsWith("extension|three|"))
        assertEquals(400_000L, cache.getCachedLength(cache.keys.single(), 0L, Long.MAX_VALUE))
    }

    @Test
    fun noMoreThanTwoOtherSourcesAreAsked() {
        play(source("one", null), source("two", null), source("three", null), source("four", seekable))
        copyWhole()
        assertEquals(listOf("one", "two", "three"), asked)
        assertTrue(cache.keys.isEmpty())
    }

    @Test
    fun filesOfAStreamThatCannotBeKeptAreClosedAndNoOtherSourceIsAsked() {
        play(source("pipe", { stream(PluginContract.TransportType.PIPE_FD, seekable = false) }), source("two", seekable))
        copyWhole()
        assertEquals(listOf("pipe"), asked)
        assertEquals(2, opened.size)
        assertFalse("a file stayed open", opened.any { it.fileDescriptor.valid() })
        assertTrue(cache.keys.isEmpty())
    }

    @Test
    fun theSearchSaysWhyNoSourceWasFound() {
        play(source("one", seekable))
        assertEquals("one", RouteSearch(app, song, Tier.CONTEXT).find()?.providerId)
        // A second row right after the first waits for the spacing of the source.
        val paced = RouteSearch(app, song, Tier.CONTEXT)
        assertNull(paced.find())
        assertEquals("paced", paced.reason)
        assertTrue(paced.isOrdinary)
        // Without the source only Direct is left, which does not cache ahead here.
        val direct = RouteSearch(app, song, Tier.NEXT, skip = setOf("one"))
        assertNull(direct.find())
        assertEquals("direct-only", direct.reason)
    }

    /** The opening of a song that plays from Google Drive was fetched from an extension as well. */
    @Test
    fun aSongInDriveNeedsNoSource() {
        play(source("one", seekable))
        assertFalse(copies.playsWithoutSource(app, song))
        DriveStore.update(app) { it.copy(connected = true) }
        try {
            DriveCopies.add(
                app,
                DriveCopy(
                    file = "file", name = PlaybackCache.CopyName("one", "HIGH", song.spotifyTrackId, "", "asset"), song = song,
                    bytes = 8_000_000L, container = "m4a", quality = "320 kbps", waitedMs = 0L, sentAt = 1L, chosen = true,
                ),
            )
            online(app)
            assertTrue(copies.playsWithoutSource(app, song))
            assertEquals(emptyList<String>(), asked)
        } finally {
            DriveSongs.forget(app)
            DriveStore.update(app) { it.copy(connected = false) }
        }
    }

    @Test
    fun aSourceThatAskedForAPauseIsPassedOver() {
        play(source("one", seekable), source("two", seekable))
        host!!.registry.recordRateLimitCooldown("one", 60_000L)
        assertEquals("two", RouteSearch(app, song, Tier.NEXT).find()?.providerId)
    }

    @Test
    fun everyCopyHasTheStorageLimitChecked() {
        val scheduled = ReflectionHelpers.getField<AtomicBoolean>(PlaybackCache, "sweepScheduled")
        scheduled.set(false)
        val audio = file()
        val target = CacheTarget("extension|orpheon.test|320|spotify:track:${song.spotifyTrackId}|a", audio.length(), WHOLE_SONG)
        assertTrue(writes.accepts(app, job, target, null))
        writes.write(app, job, target, Uri.fromFile(audio), FileDataSource(), sourceName = null)
        assertTrue("the limit was not checked after a copy", scheduled.get())
        assertFalse("the song is there", writes.accepts(app, job, target, null))
    }
}
