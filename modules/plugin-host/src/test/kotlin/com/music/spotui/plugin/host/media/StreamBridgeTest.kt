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
import android.os.Bundle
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
import com.music.spotui.plugin.host.PluginHostError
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
    fun pipeReopensForwardAndFromRecentBytesButNotBeforeThem() {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write("0123456789".toByteArray()) }
        val uri = Uri.parse("spotishit-plugin-fd://p/2")
        val factory = ParcelFileDescriptorDataSourceFactory(pipe[0], seekable = false)
        val buffer = ByteArray(16)

        val header = factory.createDataSource()
        header.open(DataSpec.Builder().setUri(uri).setPosition(0L).build())
        assertEquals(2, header.read(buffer, 0, 2))
        assertEquals("01", String(buffer, 0, 2))
        header.close()

        // A resume further on drops the bytes in between and continues from the requested byte.
        val resume = factory.createDataSource()
        resume.open(DataSpec.Builder().setUri(uri).setPosition(6L).build())
        assertEquals("6789", readAll(resume))
        resume.close()

        // A step back within the kept bytes is served from memory.
        val back = factory.createDataSource()
        back.open(DataSpec.Builder().setUri(uri).setPosition(3L).build())
        assertEquals("3456789", readAll(back))
        back.close()
        pipe[0].close()
    }

    @Test
    fun pipeRejectsAnOpenBeforeTheKeptBytes() {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write("0123456789".toByteArray()) }
        val uri = Uri.parse("spotishit-plugin-fd://p/3")
        val cursor = PipeCursor(pipe[0], historyBytes = 2)
        val first = ParcelFileDescriptorDataSource(pipe[0], seekable = false, pipe = cursor)
        first.open(DataSpec.Builder().setUri(uri).setPosition(0L).build())
        assertEquals("0123456789", readAll(first))
        first.close()

        val kept = ParcelFileDescriptorDataSource(pipe[0], seekable = false, pipe = cursor)
        kept.open(DataSpec.Builder().setUri(uri).setPosition(8L).build())
        assertEquals("89", readAll(kept))
        kept.close()

        val early = ParcelFileDescriptorDataSource(pipe[0], seekable = false, pipe = cursor)
        var caught: DataSourceException? = null
        try {
            early.open(DataSpec.Builder().setUri(uri).setPosition(3L).build())
        } catch (e: DataSourceException) {
            caught = e
        }
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, caught?.reason)
        pipe[0].close()
    }

    private fun readAll(source: androidx.media3.datasource.DataSource): String {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(3)
        while (true) {
            val read = source.read(chunk, 0, chunk.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(chunk, 0, read)
        }
        return out.toString(Charsets.US_ASCII.name())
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

    /** Records the holds the bridge takes and when each one ends. */
    private class LeaseRecorder {
        val taken = mutableListOf<Pair<String, Long>>()
        var open = 0
        val provider: (String, ParcelFileDescriptor, Long) -> AutoCloseable? = { pluginId, _, maxHoldMs ->
            taken += pluginId to maxHoldMs
            open += 1
            AutoCloseable { open -= 1 }
        }
    }

    @Test
    fun pipeStreamHoldsTheExtensionUntilThePipeEnds() {
        val leases = LeaseRecorder()
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val writer = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        writer.write("abcd".toByteArray())
        writer.flush()
        val bridged = PluginStreamBridge(producerLease = leases.provider).bridge(
            pluginId = "org.example.pipe",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.PIPE_FD,
                streamFd = pipe[0],
            ),
        ) as PluginHostResult.Success
        assertEquals(listOf("org.example.pipe" to PluginStreamBridge.PIPE_LEASE_MAX_MS), leases.taken)
        val ds = bridged.value.dataSourceFactory.createDataSource()
        try {
            ds.open(DataSpec(bridged.value.mediaItem.localConfiguration!!.uri))
            val buffer = ByteArray(16)
            assertEquals(4, ds.read(buffer, 0, buffer.size))
            assertEquals(1, leases.open)
            writer.close()
            assertEquals(C.RESULT_END_OF_INPUT, ds.read(buffer, 0, buffer.size))
            assertEquals(0, leases.open)
        } finally {
            ds.close()
            bridged.value.close()
        }
        assertEquals(0, leases.open)
    }

    @Test
    fun growingFileHoldsTheExtensionUntilItReachesItsDeclaredLength() {
        val leases = LeaseRecorder()
        val file = File.createTempFile("growing-audio", ".bin")
        file.deleteOnExit()
        file.writeBytes("abcd".toByteArray())
        val bridged = PluginStreamBridge(producerLease = leases.provider).bridge(
            pluginId = "org.example.growing",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
                seekable = true,
                audio = com.music.spotui.plugin.api.v1.AudioMetadata(contentLengthBytes = 8L),
                extras = android.os.Bundle().apply {
                    putBoolean(PluginStreamBridge.EXTRA_PROGRESSIVE_FD, true)
                },
            ),
        ) as PluginHostResult.Success
        assertEquals(listOf("org.example.growing" to PluginStreamBridge.GROWING_LEASE_MAX_MS), leases.taken)
        val uri = bridged.value.mediaItem.localConfiguration!!.uri
        val first = bridged.value.dataSourceFactory.createDataSource()
        try {
            assertEquals(8L, first.open(DataSpec(uri)))
            assertEquals(4, first.read(ByteArray(8), 0, 8))
            assertEquals(1, leases.open)
        } finally {
            first.close()
        }
        // Closing one reader of a seekable file does not end the hold: a seek opens another.
        assertEquals(1, leases.open)
        file.appendBytes("efgh".toByteArray())
        val second = bridged.value.dataSourceFactory.createDataSource()
        try {
            assertEquals(4L, second.open(DataSpec(uri, 4L, C.LENGTH_UNSET.toLong())))
            assertEquals(0, leases.open)
        } finally {
            second.close()
            bridged.value.close()
        }
        assertEquals(0, leases.open)
    }

    @Test
    fun growingFileThatStopsGrowingEndsTheHoldWithTheFailedRead() {
        val file = File.createTempFile("stalled-audio", ".bin")
        file.deleteOnExit()
        file.writeBytes("abcd".toByteArray())
        var open = 1
        val lease = ProducerLease(AutoCloseable { open -= 1 })
        val ds = ParcelFileDescriptorDataSource(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
            seekable = true,
            declaredLengthBytes = 8L,
            growing = true,
            stallTimeoutMs = 100L,
            producerLease = lease,
        )
        try {
            ds.open(DataSpec(Uri.parse("spotishit-plugin-fd://p/stall")))
            assertEquals(4, ds.read(ByteArray(8), 0, 8))
            assertEquals(1, open)
            var caught: DataSourceException? = null
            try {
                ds.read(ByteArray(8), 0, 8)
            } catch (e: DataSourceException) {
                caught = e
            }
            assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, caught?.reason)
            assertEquals(0, open)
        } finally {
            ds.close()
        }
    }

    /** A growing file that a reader opened before the extension finished writing it. */
    private fun growingSource(file: File, lease: ProducerLease) = ParcelFileDescriptorDataSource(
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
        seekable = true,
        declaredLengthBytes = 8L,
        growing = true,
        producerLease = lease,
    )

    /**
     * Reads a file from [from] on, of which 500 KB arrive in a second, and returns the
     * milliseconds after which each of [marks] bytes were read, and how often the reader woke up
     * in the last second. The time is counted by the waits, so a busy computer changes nothing.
     */
    private fun readArriving(from: Int, marks: List<Int>): Pair<List<Long>, Int> {
        val file = File.createTempFile("arriving", ".bin").apply { deleteOnExit() }
        val total = from + marks.last()
        file.writeBytes(ByteArray(from))
        var now = 0L
        val woken = ArrayList<Long>()
        val source = ParcelFileDescriptorDataSource(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
            seekable = true,
            declaredLengthBytes = total.toLong(),
            growing = true,
            pause = { ms ->
                now += ms
                woken += now
                val there = minOf(total.toLong(), from + now * 500L)
                file.appendBytes(ByteArray((there - file.length()).toInt()))
            },
        )
        try {
            source.open(DataSpec(Uri.parse("spotishit-plugin-fd://p/arriving"), from.toLong(), C.LENGTH_UNSET.toLong()))
            val buffer = ByteArray(64 * 1024)
            var read = 0
            val reached = marks.map { mark ->
                while (read < mark) read += source.read(buffer, 0, buffer.size)
                now
            }
            return reached to woken.count { it > now - 1_000L }
        } finally {
            source.close()
        }
    }

    @Test
    fun aReaderOfAnArrivingFileRestsOnceTheSongPlays() {
        for (from in listOf(0, 3_000_000)) {
            val (reached, wakeUps) = readArriving(from, listOf(1, 500_000, 2_000_000, 4_000_000))
            assertEquals("the first byte, from $from", 15L, reached[0])
            assertEquals("a second of the file", 1_005L, reached[1])
            assertEquals("the part a song begins with", 4_005L, reached[2])
            assertTrue("the end comes at ${reached[3]} ms", reached[3] <= 8_100L)
            assertTrue("$wakeUps wake-ups in a second", wakeUps <= 10)
        }
    }

    @Test
    fun growingFileThatCompletesBetweenSizeChecksEndsTheHoldWhenItsEndIsRead() {
        val file = File.createTempFile("growing-end", ".bin")
        file.deleteOnExit()
        file.writeBytes("abcd".toByteArray())
        var open = 1
        val ds = growingSource(file, ProducerLease(AutoCloseable { open -= 1 }))
        try {
            assertEquals(8L, ds.open(DataSpec(Uri.parse("spotishit-plugin-fd://p/end"))))
            // The first read checks the size (4 of 8 bytes); the next check is a second later.
            assertEquals(4, ds.read(ByteArray(8), 0, 8))
            assertEquals(1, open)
            file.appendBytes("efgh".toByteArray())
            assertEquals(4, ds.read(ByteArray(8), 0, 8))
            // The last bytes were read inside the throttle window, and the hold ends with them.
            assertEquals(0, open)
            assertEquals(C.RESULT_END_OF_INPUT, ds.read(ByteArray(8), 0, 8))
        } finally {
            ds.close()
        }
        assertEquals(0, open)
    }

    @Test
    fun closingAReaderOfAGrowingFileThatHasCompletedEndsTheHold() {
        val file = File.createTempFile("growing-close", ".bin")
        file.deleteOnExit()
        file.writeBytes("abcd".toByteArray())
        var open = 1
        val ds = growingSource(file, ProducerLease(AutoCloseable { open -= 1 }))
        try {
            ds.open(DataSpec(Uri.parse("spotishit-plugin-fd://p/close")))
            assertEquals(2, ds.read(ByteArray(2), 0, 2))
            file.appendBytes("efgh".toByteArray())
            // The player stops reading before the end; the next size check would be a second later.
            assertEquals(2, ds.read(ByteArray(2), 0, 2))
            assertEquals(1, open)
        } finally {
            ds.close()
        }
        assertEquals(0, open)
    }

    @Test
    fun closingAReaderOfAnIncompleteGrowingFileKeepsTheHold() {
        val file = File.createTempFile("growing-open", ".bin")
        file.deleteOnExit()
        file.writeBytes("abcd".toByteArray())
        var open = 1
        val ds = growingSource(file, ProducerLease(AutoCloseable { open -= 1 }))
        try {
            ds.open(DataSpec(Uri.parse("spotishit-plugin-fd://p/open")))
            assertEquals(4, ds.read(ByteArray(8), 0, 8))
        } finally {
            ds.close()
        }
        // A seek opens another reader, and the extension still has bytes to write.
        assertEquals(1, open)
    }

    @Test
    fun needsProducerMatchesTheStreamsTheBridgeHolds() {
        val file = File.createTempFile("producer-check", ".bin")
        file.deleteOnExit()
        file.writeBytes(ByteArray(8))
        // Every descriptor opened here is closed when the test ends.
        val opened = mutableListOf<ParcelFileDescriptor>()
        fun fd() = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { opened += it }
        val progressive = android.os.Bundle().apply { putBoolean(PluginStreamBridge.EXTRA_PROGRESSIVE_FD, true) }
        val pipe = ParcelFileDescriptor.createReliablePipe()
        try {
            assertTrue(PluginStreamBridge.needsProducer(StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.PIPE_FD,
                streamFd = pipe[0],
            )))
            assertTrue(PluginStreamBridge.needsProducer(StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = fd(),
                seekable = true,
                audio = com.music.spotui.plugin.api.v1.AudioMetadata(contentLengthBytes = 8L),
                extras = progressive,
            )))
            assertTrue(!PluginStreamBridge.needsProducer(StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = fd(),
                seekable = true,
            )))
            assertTrue(!PluginStreamBridge.needsProducer(StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = fd(),
                seekable = true,
                extras = progressive,
            )))
            assertTrue(!PluginStreamBridge.needsProducer(StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.URL,
                streamUrl = "https://example.org/a.mp3",
            )))
        } finally {
            pipe[0].close()
            pipe[1].close()
            opened.forEach { runCatching { it.close() } }
        }
    }

    @Test
    fun completeFileTakesNoHoldAndClosingAStandbyEndsAPendingOne() {
        val leases = LeaseRecorder()
        val file = File.createTempFile("complete-audio", ".bin")
        file.deleteOnExit()
        file.writeBytes(ByteArray(64))
        val complete = PluginStreamBridge(producerLease = leases.provider).bridge(
            pluginId = "org.example.complete",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.SEEKABLE_FD,
                streamFd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
                seekable = true,
            ),
        ) as PluginHostResult.Success
        assertTrue(leases.taken.isEmpty())
        complete.value.close()

        // A standby that is cancelled before it is read closes its source, which ends the hold.
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val standby = PluginStreamBridge(producerLease = leases.provider).bridge(
            pluginId = "org.example.pipe",
            streamResult = StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.PIPE_FD,
                streamFd = pipe[0],
            ),
        ) as PluginHostResult.Success
        assertEquals(1, leases.open)
        standby.value.close()
        standby.value.close()
        assertEquals(0, leases.open)
        pipe[1].close()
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
    fun aStreamThatNamesARangeSizeIsReadInRanges() {
        fun stream(rangeBytes: Long) = StreamResult(
            status = PluginContract.StreamStatus.OK,
            transportType = PluginContract.TransportType.URL,
            streamUrl = "https://example.invalid/audio?clen=1000",
            extras = Bundle().apply { putLong(PluginStreamBridge.EXTRA_RANGE_BYTES, rangeBytes) },
        )
        assertTrue(PluginStreamBridge.httpFactory(stream(rangeBytes = 512), null).createDataSource() is RangedReadDataSource)
        assertTrue(PluginStreamBridge.httpFactory(stream(rangeBytes = 0), null) is HeaderInjectingHttpDataSourceFactory)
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
    fun aProtectedStreamWithoutWidevineIsAnInvalidResult() {
        for (scheme in listOf(null, "playready")) {
            val bridged = PluginStreamBridge().bridge(
                pluginId = "org.example.drm",
                streamResult = StreamResult(
                    streamUrl = "https://example.invalid/master.m3u8",
                    drmScheme = scheme,
                    licenseUrl = "https://example.invalid/license",
                ),
            )
            assertTrue((bridged as PluginHostResult.Failure).error is PluginHostError.InvalidStreamResult)
        }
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
