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
import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class StreamBridgeTest {

    @Test
    fun introStartsOfflineAndResumesHttpAtTheFirstUnreadByteAcrossSeeks() {
        val audio = "abcdefgh".toByteArray()
        val reads = mutableListOf<Long>()
        val upstream = ByteArrayDataSource(audio)
        val source = IntroPrefixDataSource(upstream, 4, audio.size.toLong()) { buffer, offset, length, position ->
            reads += position
            audio.copyInto(buffer, offset, position.toInt(), position.toInt() + length)
            length
        }
        val uri = Uri.parse("https://example.invalid/audio")
        val buffer = ByteArray(8)
        assertEquals(5L, source.open(DataSpec(uri, 2, 5)))
        assertEquals(2, source.read(buffer, 0, 8))
        assertEquals(null, upstream.uri)
        assertEquals(3, source.read(buffer, 2, 6))
        assertEquals("cdefg", String(buffer, 0, 5))
        source.close()
        assertEquals(2L, source.open(DataSpec(uri, 6, 2)))
        assertEquals(2, source.read(buffer, 0, 8))
        assertEquals("gh", String(buffer, 0, 2))
        source.close()
        assertEquals(listOf(2L), reads)
    }

    @Test
    fun bridgesExamplePluginPipeStreamToMedia3DataSourceAndReadsValidWav() {
        val exampleBinder = ExampleTonePluginFixtureBinder()
        val media = exampleBinder.mediaSource
        val track = TrackDescriptor(spotishitTrackId = "spotify:track:test", title = "Sine")
        val match = media.matchTrack(track)
        val stream = media.resolveStream(track, match)

        val bridged = PluginStreamBridge().bridge(
            pluginId = "com.music.spotui.plugin.example.tone",
            streamResult = stream,
            title = match.matchedTitle,
            artist = match.matchedArtists.firstOrNull(),
        )
        assertTrue(bridged is PluginHostResult.Success)
        val sourceBundle = (bridged as PluginHostResult.Success).value
        assertEquals("audio/wav", sourceBundle.mediaItem.localConfiguration?.mimeType)

        val dataSource = sourceBundle.dataSourceFactory.createDataSource()
        val buffer = ByteArray(1024)
        val collected = ByteArrayOutputStream()
        try {
            dataSource.open(DataSpec(sourceBundle.mediaItem.localConfiguration!!.uri))
            while (true) {
                val read = dataSource.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                collected.write(buffer, 0, read)
            }
        } finally {
            dataSource.close()
        }

        val expectedWav = TestPluginFixtures.buildWavToneBytes(frequencyHz = 440, durationMs = 50L)
        val actual = collected.toByteArray()
        assertEquals("RIFF", String(actual.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(actual.copyOfRange(8, 12), Charsets.US_ASCII))
        assertArrayEquals(expectedWav, actual)
    }

    @Test
    fun pipeDataSourceRejectsNonZeroSeekPosition() {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        pipe[1].close()
        val dataSource = ParcelFileDescriptorDataSource(pipe[0], seekable = false)
        try {
            var caught: DataSourceException? = null
            try {
                dataSource.open(DataSpec.Builder().setUri(Uri.parse("spotishit-plugin-fd://p/1")).setPosition(16L).build())
            } catch (e: DataSourceException) {
                caught = e
            }
            assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, caught?.reason)
        } finally {
            dataSource.close()
        }
    }

    @Test
    fun seekableFdDataSourceSupportsRandomAccessSeek() {
        val tempFile = File.createTempFile("seekable-audio", ".bin")
        tempFile.deleteOnExit()
        val payload = ByteArray(256) { it.toByte() }
        tempFile.writeBytes(payload)

        val pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val bridged = PluginStreamBridge().bridge(
            pluginId = "org.example.seekable",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = pfd,
                seekable = true,
            ),
        ) as PluginHostResult.Success

        val ds = bridged.value.dataSourceFactory.createDataSource()
        try {
            val remaining = ds.open(
                DataSpec.Builder()
                    .setUri(bridged.value.mediaItem.localConfiguration!!.uri)
                    .setPosition(100L)
                    .build(),
            )
            assertEquals(156L, remaining)
            val out = ByteArray(10)
            val read = ds.read(out, 0, 10)
            assertEquals(10, read)
            assertArrayEquals(payload.copyOfRange(100, 110), out)
            ds.close()

            // Verify seekable reopen works on the same DataSource after close() (ExoPlayer seek/retry pattern).
            val remaining2 = ds.open(
                DataSpec.Builder()
                    .setUri(bridged.value.mediaItem.localConfiguration!!.uri)
                    .setPosition(200L)
                    .build(),
            )
            assertEquals(56L, remaining2)
            val out2 = ByteArray(10)
            assertEquals(10, ds.read(out2, 0, 10))
            assertArrayEquals(payload.copyOfRange(200, 210), out2)

            val fromStart = bridged.value.dataSourceFactory.createDataSource()
            try {
                assertEquals(256L, fromStart.open(DataSpec(bridged.value.mediaItem.localConfiguration!!.uri)))
                assertEquals(10, fromStart.read(out, 0, 10))
                assertArrayEquals(payload.copyOfRange(0, 10), out)
                assertEquals(10, ds.read(out2, 0, 10))
                assertArrayEquals(payload.copyOfRange(210, 220), out2)
            } finally {
                fromStart.close()
            }
        } finally {
            ds.close()
            bridged.value.close()
        }
    }

    @Test
    fun urlStreamInjectsHeadersIntoHttpDataSourceFactory() {
        val bridged = PluginStreamBridge(defaultUserAgent = "Spotishit/1.0").bridge(
            pluginId = "org.example.url",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.URL,
                streamUrl = "https://cdn.example.invalid/track.flac",
                headers = listOf(
                    HeaderEntry("X-Provider-Client", "token-123"),
                    HeaderEntry("User-Agent", "CustomPluginUA/2.0"),
                ),
            ),
        ) as PluginHostResult.Success

        val factory = bridged.value.dataSourceFactory as HeaderInjectingHttpDataSourceFactory
        assertEquals("CustomPluginUA/2.0", factory.resolvedUserAgent())
        assertEquals(mapOf("X-Provider-Client" to "token-123"), factory.injectedHeadersSnapshot())
    }

    @Test
    fun drmManifestMapsToWidevineMediaItemWithoutNetwork() {
        val bridged = PluginStreamBridge().bridge(
            pluginId = "org.example.drm",
            streamResult = StreamResult(
                streamUrl = "https://example.invalid/master.m3u8",
                drmScheme = "widevine",
                licenseUrl = "https://example.invalid/license",
                licenseHeaders = mapOf("Authorization" to "Bearer test", "X-Test" to "yes"),
            ),
        ) as PluginHostResult.Success

        val config = bridged.value.mediaItem.localConfiguration!!
        val drm = config.drmConfiguration!!
        assertEquals("https://example.invalid/master.m3u8", config.uri.toString())
        assertEquals(androidx.media3.common.C.WIDEVINE_UUID, drm.scheme)
        assertEquals("https://example.invalid/license", drm.licenseUri.toString())
        assertEquals(mapOf("Authorization" to "Bearer test", "X-Test" to "yes"), drm.licenseRequestHeaders)
        assertTrue(drm.multiSession)
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_M3U8, config.mimeType)
        bridged.value.close()
    }

    @Test
    fun introPrefixSeeksPastPrefixAndPropagatesUpstreamNetworkDrop() {
        val fullPayload = "0123456789ABCDEF".toByteArray()
        val prefix = fullPayload.copyOfRange(0, 8)
        var failUpstream = false
        val upstream = object : androidx.media3.datasource.BaseDataSource(true) {
            private var pos = 0
            private var rem = 0
            override fun open(dataSpec: DataSpec): Long {
                if (failUpstream) throw java.io.IOException("Simulated network drop")
                pos = dataSpec.position.toInt()
                rem = if (dataSpec.length == C.LENGTH_UNSET.toLong()) fullPayload.size - pos else dataSpec.length.toInt()
                return rem.toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (failUpstream) throw java.io.IOException("Simulated network drop")
                if (rem <= 0 || pos >= fullPayload.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, rem, fullPayload.size - pos)
                fullPayload.copyInto(buffer, offset, pos, pos + n)
                pos += n
                rem -= n
                return n
            }
            override fun getUri(): Uri? = Uri.parse("https://example.invalid/stream")
            override fun close() = Unit
        }
        val source = IntroPrefixDataSource(upstream, prefix.size.toLong(), fullPayload.size.toLong()) { buf, off, len, p ->
            val start = p.toInt()
            val n = minOf(len, prefix.size - start)
            prefix.copyInto(buf, off, start, start + n)
            n
        }
        val uri = Uri.parse("https://example.invalid/stream")
        val buf = ByteArray(16)

        // Start inside prefix cleanly.
        source.open(DataSpec(uri, 0, 8))
        assertEquals(8, source.read(buf, 0, 8))
        assertEquals("01234567", String(buf, 0, 8))
        source.close()

        // Seek past cached prefix resumes over upstream cleanly.
        assertEquals(6L, source.open(DataSpec(uri, 10, 6)))
        assertEquals(6, source.read(buf, 0, 6))
        assertEquals("ABCDEF", String(buf, 0, 6))
        source.close()

        // Network drop when opening upstream past prefix throws IOException cleanly.
        failUpstream = true
        var threw = false
        try {
            source.open(DataSpec(uri, 10, 6))
        } catch (_: java.io.IOException) {
            threw = true
        } finally {
            source.close()
        }
        assertTrue(threw)
    }

    @Test
    fun bridgePopulatesArtworkUriAlbumAndNormalizesFilePaths() {
        val exampleBinder = ExampleTonePluginFixtureBinder()
        val media = exampleBinder.mediaSource
        val track = TrackDescriptor(spotishitTrackId = "spotify:track:art", title = "Rip Out Your Eyes")
        val match = media.matchTrack(track)
        val stream = media.resolveStream(track, match)

        val remote = PluginStreamBridge().bridge(
            pluginId = "com.music.spotui.plugin.example.tone",
            streamResult = stream,
            title = "Rip Out Your Eyes",
            artist = "Marino",
            coverUri = "https://i.scdn.co/image/ab67616d0000b273cover",
            album = "Marino Single",
        )
        assertTrue(remote is PluginHostResult.Success)
        val remoteMeta = (remote as PluginHostResult.Success).value.mediaItem.mediaMetadata
        assertEquals("Rip Out Your Eyes", remoteMeta.title?.toString())
        assertEquals("Marino", remoteMeta.artist?.toString())
        assertEquals("Marino Single", remoteMeta.albumTitle?.toString())
        assertEquals(Uri.parse("https://i.scdn.co/image/ab67616d0000b273cover"), remoteMeta.artworkUri)
        (remote).value.close()

        val local = PluginStreamBridge().bridge(
            pluginId = "com.music.spotui.plugin.example.tone",
            streamResult = media.resolveStream(track, match),
            title = "Local Track",
            artist = "Artist",
            coverUri = "/storage/emulated/0/Music/cover.jpg",
        )
        assertTrue(local is PluginHostResult.Success)
        val localMeta = (local as PluginHostResult.Success).value.mediaItem.mediaMetadata
        assertEquals("file:///storage/emulated/0/Music/cover.jpg", localMeta.artworkUri?.toString())
        (local).value.close()
    }
}
