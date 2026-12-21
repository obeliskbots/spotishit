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

package com.music.spotui.lossless

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Streams are checked from the bytes the playback cache already holds, which Media3 stores as
 * separate span files. These tests write a FLAC file into a real [SimpleCache] in small pieces
 * and check that [LosslessCheck] joins them back into the original bytes, decodes them, and asks
 * for another try while only the start of the file is cached.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LosslessCacheReadTest {

    private val context = RuntimeEnvironment.getApplication()
    private val folder = File(context.cacheDir, "lossless-${System.nanoTime()}")
    private val cache = SimpleCache(folder, NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
    private val flac = requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/tone_16_44_stereo.flac")).readBytes()
    private val alac = requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/tone_24_48_stereo_alac.m4a")).readBytes()

    @After
    fun release() {
        cache.release()
        folder.deleteRecursively()
    }

    @Test
    fun joinsCachedSpansIntoTheOriginalBytes() {
        write("song", 0, flac.size, piece = 16 * 1024)
        setLength("song", flac.size.toLong())

        assertArrayEquals(flac, LosslessCheck.readSpans(cache, "song", flac.size))
        assertArrayEquals(flac.copyOf(70_000), LosslessCheck.readSpans(cache, "song", 70_000))
        assertNull(LosslessCheck.readSpans(cache, "song", flac.size + 1))
    }

    @Test
    fun checksAWholeCachedFileOnce() {
        write("song", 0, flac.size, piece = 16 * 1024)
        setLength("song", flac.size.toLong())

        val outcome = LosslessCheck.checkCache(cache, "song", skipSeconds = 0.0)
        val report = requireNotNull(outcome.result?.report)
        assertEquals(44_100, report.sampleRate)
        assertEquals(16, report.bitsPerSample)
        assertEquals(flac.size, outcome.bytes)
        // The fixture is 1.5 s long, too short for a verdict, but the whole file is cached.
        assertEquals(LosslessVerdict.Kind.TOO_QUIET, outcome.result!!.verdict.kind)
        assertFalse(outcome.retry)
    }

    @Test
    fun aKnownContentKeySkipsTheDecoding() {
        write("song", 0, flac.size, piece = 16 * 1024)
        setLength("song", flac.size.toLong())
        val content = requireNotNull(LosslessCheck.contentKey(FlacReader.streamInfo(flac)))
        assertTrue(content.startsWith("md5|0d70b99da4388060d3b808995a2c2d85|"))
        val stored = LosslessVerdict(LosslessVerdict.Kind.VERIFIED, "Lossless verified", "", null, 0, 16)

        val outcome = LosslessCheck.checkCache(cache, "song", skipSeconds = 0.0) { key -> stored.takeIf { key == content } }
        assertEquals(stored, outcome.stored)
        assertNull(outcome.result)
        assertEquals(content, outcome.contentKey)

        // Without a stored result the file is decoded and the content key comes back for storing.
        val fresh = LosslessCheck.checkCache(cache, "song", skipSeconds = 0.0)
        assertNull(fresh.stored)
        assertNotNull(fresh.result)
        assertEquals(content, fresh.contentKey)
    }

    @Test
    fun theTrackKeyIgnoresTheStreamAddress() {
        val a = LosslessCheck.trackKey("extension|orpheon.flac|lossless|spotify:track:1|https://a.example/x?sig=1", 44_100, 2)
        val b = LosslessCheck.trackKey("extension|orpheon.flac|lossless|spotify:track:1|https://b.example/y?sig=2", 44_100, 2)
        assertEquals(a, b)
        assertNotEquals(a, LosslessCheck.trackKey("extension|orpheon.flac|lossless|spotify:track:1|x", 96_000, 2))
        assertNotEquals(a, LosslessCheck.trackKey("extension|orpheon.other|lossless|spotify:track:1|x", 44_100, 2))
        assertNull(LosslessCheck.trackKey("file:/sdcard/a.flac", 44_100, 2))
    }

    @Test
    fun asksAgainWhileOnlyTheStartIsCached() {
        write("song", 0, 40_000, piece = 16 * 1024)
        setLength("song", flac.size.toLong())

        val outcome = LosslessCheck.checkCache(cache, "song", skipSeconds = 0.0)
        assertTrue(outcome.retry)
        assertNotEquals(LosslessVerdict.Kind.VERIFIED, outcome.result?.verdict?.kind)
    }

    @Test
    fun waitsWhenTheStartOfTheFileIsMissing() {
        write("song", 20_000, flac.size - 20_000, piece = 16 * 1024)
        setLength("song", flac.size.toLong())

        assertNull(LosslessCheck.readSpans(cache, "song", 1024))
        val outcome = LosslessCheck.checkCache(cache, "song", skipSeconds = 0.0)
        assertNull(outcome.result)
        assertTrue(outcome.retry)
    }

    @Test
    fun checksACachedAlacStream() {
        write("alac", 0, alac.size, piece = 16 * 1024, source = alac)
        setLength("alac", alac.size.toLong())

        val outcome = LosslessCheck.checkCache(cache, "alac", skipSeconds = 0.0)
        val report = requireNotNull(outcome.result?.report)
        assertEquals(48_000, report.sampleRate)
        assertEquals(24, report.bitsPerSample)
        assertEquals(2, report.channels)
        assertEquals(alac.size, outcome.bytes)
        assertFalse(outcome.retry)
    }

    @Test
    fun checksASavedAlacFile() {
        val file = File(context.cacheDir, "saved-alac-${System.nanoTime()}.m4a")
        file.writeBytes(alac)
        val verdict = LosslessCheck.checkSavedFile(context, file.absolutePath)
        assertNotNull(verdict)
        file.delete()
    }

    @Test
    fun aTapKeepsTheOpeningOfAPipeStreamAndIsChecked() {
        val uri = android.net.Uri.parse("spotishit-fd://test.provider/${System.nanoTime()}")
        val key = "extension|test.provider|lossless|spotify:track:1|pipe:48000:24"
        val upstream = androidx.media3.datasource.DataSource.Factory { androidx.media3.datasource.ByteArrayDataSource(alac) }
        val factory = LosslessTap.wrap(context, upstream, uri, key)
        assertEquals(key, LosslessTap.keyFor(uri))
        val tap = requireNotNull(LosslessTap.find(uri))

        // The player reads the stream from the start in pieces; every byte is passed on unchanged.
        val source = factory.createDataSource()
        source.open(androidx.media3.datasource.DataSpec(uri))
        val read = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(7_000)
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == androidx.media3.common.C.RESULT_END_OF_INPUT) break
            read.write(buffer, 0, count)
            if (read.size() in 20_000..26_999) {
                // Part of the stream so far: the check asks to try again later.
                val partial = LosslessCheck.checkTap(tap, skipSeconds = 0.0) { null }
                assertTrue(partial.retry)
            }
        }
        source.close()
        assertArrayEquals(alac, read.toByteArray())
        assertEquals(alac.size.toLong(), tap.bytes)
        assertTrue(tap.ended)
        assertArrayEquals(alac.copyOf(100), LosslessTap.read(tap, 100))

        val outcome = LosslessCheck.checkTap(tap, skipSeconds = 0.0) { null }
        val report = requireNotNull(outcome.result?.report)
        assertEquals(48_000, report.sampleRate)
        assertEquals(24, report.bitsPerSample)
        assertFalse(outcome.retry)

        LosslessTap.release(tap)
        assertNull(LosslessTap.find(uri))
        assertNull(LosslessTap.read(tap, 100))
        // The key stays registered, so a stored result is found while the song plays.
        assertEquals(key, LosslessTap.keyFor(uri))
    }

    @Test
    fun verifiedResultsFromTheFirstStoreVersionAreCheckedAgain() {
        fun store(version: Int) = """{"version":$version,"items":{
            "a":{"kind":"VERIFIED","label":"Lossless verified","detail":"","cutoff":0,"top":22000,"bits":16,"source":"X"},
            "b":{"kind":"HIRES_VERIFIED","label":"Hi-Res verified","detail":"","cutoff":0,"top":40000,"bits":24,"source":"X"},
            "c":{"kind":"LOSSY_SOURCE","label":"Likely from a lossy file","detail":"","cutoff":16000,"top":16000,"bits":16,"source":"X"},
            "d":{"kind":"NOT_A_KIND"}}}"""
        assertEquals(listOf("c"), LosslessCheck.parseStore(store(1)).map { it.first })
        val current = LosslessCheck.parseStore(store(2))
        assertEquals(listOf("a", "b", "c"), current.map { it.first })
        assertEquals(16_000, current[2].second.verdict.cutoffHz)
        assertEquals("X", current[0].second.source)
    }

    @Test
    fun onlyLosslessFormatsAreTapped() {
        assertTrue(LosslessTap.wanted("audio/mp4", "alac", "m4a"))
        assertTrue(LosslessTap.wanted("audio/flac", null, null))
        assertTrue(LosslessTap.wanted("audio/x-flac", null, null))
        assertTrue(LosslessTap.wanted("audio/mpeg", null, "flac"))
        assertFalse(LosslessTap.wanted("audio/mp4", "aac", "m4a"))
        assertFalse(LosslessTap.wanted("audio/mpeg", null, null))
        assertFalse(LosslessTap.wanted(null, null, null))
    }

    @Test
    fun readsAnAlacHeaderLargerThanTheFirstReadAndChecksATruncatedStream() {
        // A cover of 100 KB makes the moov box larger than the 64 KB read first.
        val cover = ByteArray(100_000) { (it * 31).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
        val samples = Array(2) { ch -> IntArray(48_000 * 2) { i -> ((i * (ch + 3)) % 2_000 - 1_000) * 64 } }
        val bytes = SyntheticAlac.fragmented(samples, 48_000, 24, tags = SyntheticAlac.Tags(title = "Big cover", cover = cover))
        assertTrue(AlacReader.moovEnd(bytes, 64 * 1024) > 64 * 1024)
        val outcome = LosslessCheck.checkPrefix(bytes.size.toLong(), bytes.size.toLong(), 0.0, { null }) { bytes.copyOf(it) }
        val report = requireNotNull(outcome.result?.report) { "no report" }
        assertEquals(48_000, report.sampleRate)
        assertEquals(2.0, report.seconds, 0.01)

        // While the moov box is not complete yet, the check waits for more.
        val early = LosslessCheck.checkPrefix(80_000L, bytes.size.toLong(), 0.0, { null }) { bytes.copyOf(it) }
        assertNull(early.result)
        assertTrue(early.retry)

        // A stream cut in the middle of a fragment is still read up to the cut.
        val cut = bytes.size - 50_000
        val truncated = LosslessCheck.checkPrefix(cut.toLong(), -1L, 0.0, { null }) { bytes.copyOf(it) }
        val partial = requireNotNull(truncated.result?.report) { "no report for a truncated stream" }
        assertTrue("${partial.seconds}", partial.seconds > 0.5 && partial.seconds < 2.0)

        // A saved file with the same header is read the same way.
        val file = File(context.cacheDir, "big-cover-${System.nanoTime()}.m4a")
        file.writeBytes(bytes)
        assertNotNull(LosslessCheck.checkSavedFile(context, file.absolutePath))
        file.delete()
    }

    private fun write(key: String, from: Int, length: Int, piece: Int, source: ByteArray = flac) {
        var position = from
        val end = from + length
        while (position < end) {
            val size = minOf(piece, end - position)
            val hole = cache.startReadWrite(key, position.toLong(), size.toLong())
            val file = cache.startFile(key, position.toLong(), size.toLong())
            file.writeBytes(source.copyOfRange(position, position + size))
            cache.commitFile(file, size.toLong())
            cache.releaseHoleSpan(hole)
            position += size
        }
    }

    private fun setLength(key: String, length: Long) {
        val mutations = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(mutations, length)
        cache.applyContentMetadataMutations(key, mutations)
    }
}
