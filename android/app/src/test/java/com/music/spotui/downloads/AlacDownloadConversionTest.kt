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
import com.music.spotui.lossless.FlacReader
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An ALAC download staged by the plugin host is replaced by a FLAC file before it is saved, and
 * the outcome then describes the FLAC file; other files are left as they are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlacDownloadConversionTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val alac = requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/tone_24_48_stereo_alac.m4a")).readBytes()
    private val flac = requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/tone_16_44_stereo.flac")).readBytes()

    private fun outcome(bytes: ByteArray, committed: Boolean = false): DownloadOutcome {
        val staged = File(folder.root, "dl-request.part").also { it.writeBytes(bytes) }
        return DownloadOutcome(
            requestId = "request",
            providerId = "test.provider",
            stagingFile = staged,
            metadata = AudioMetadata(
                mimeType = "audio/mp4",
                container = "m4a",
                codec = "alac",
                bitrateKbps = 2_300,
                bitDepth = 24,
                sampleRateHz = 48_000,
                qualityLabel = "ALAC 24-bit · 48 kHz",
                lossless = true,
                contentLengthBytes = bytes.size.toLong(),
            ),
            committed = committed,
        )
    }

    @Test
    fun replacesAnAlacDownloadWithFlac() {
        val original = outcome(alac)
        val converted = AlacDownloadConversion.toFlac(original, "Tone") { false }
        assertEquals("alac", converted.convertedFrom)
        val file = requireNotNull(converted.outcome.stagingFile)
        assertEquals("dl-request.flac", file.name)
        assertTrue(file.isFile)
        assertFalse("the ALAC file is removed", original.stagingFile!!.exists())
        assertFalse(File(folder.root, "dl-request.flac.tmp").exists())
        val metadata = converted.outcome.metadata
        assertEquals("audio/flac", metadata.mimeType)
        assertEquals("flac", metadata.container)
        assertEquals("flac", metadata.codec)
        assertEquals(24, metadata.bitDepth)
        assertEquals(48_000, metadata.sampleRateHz)
        assertEquals(2, metadata.channels)
        assertEquals("FLAC 24-bit · 48 kHz", metadata.qualityLabel)
        assertTrue(metadata.lossless)
        assertEquals(file.length(), metadata.contentLengthBytes)
        assertEquals("request", converted.outcome.requestId)
        val info = assertNotNullValue(FlacReader.streamInfo(file.readBytes()))
        assertEquals(12_000L, info.totalSamples)
    }

    @Test
    fun leavesOtherFilesAndSavedOutcomesAlone() {
        val flacOutcome = outcome(flac)
        val unchanged = AlacDownloadConversion.toFlac(flacOutcome, "Tone") { false }
        assertSame(flacOutcome, unchanged.outcome)
        assertNull(unchanged.convertedFrom)

        val committed = outcome(alac, committed = true)
        assertSame(committed, AlacDownloadConversion.toFlac(committed, "Tone") { false }.outcome)
        assertTrue(committed.stagingFile!!.exists())
    }

    @Test
    fun keepsTheAlacFileWhenItCannotBeConverted() {
        // An MP4 whose audio is cut off in the middle of a packet.
        val damaged = outcome(alac.copyOf(alac.size - 20_000))
        val result = AlacDownloadConversion.toFlac(damaged, "Tone") { false }
        assertSame(damaged, result.outcome)
        assertTrue(damaged.stagingFile!!.exists())
        assertFalse(File(folder.root, "dl-request.flac.tmp").exists())
        assertFalse(File(folder.root, "dl-request.flac").exists())
    }

    @Test
    fun removesThePartialFileWhenTheDownloadStops() {
        val stopped = outcome(alac)
        try {
            AlacDownloadConversion.toFlac(stopped, "Tone") { true }
            fail("the conversion did not stop")
        } catch (_: CancellationException) {
        }
        assertFalse(File(folder.root, "dl-request.flac.tmp").exists())
        assertTrue(stopped.stagingFile!!.exists())
    }

    @Test
    fun labelsLikeExtensionsDo() {
        assertEquals("FLAC 16-bit · 44.1 kHz", AlacDownloadConversion.qualityLabel(16, 44_100))
        assertEquals("FLAC 24-bit · 96 kHz", AlacDownloadConversion.qualityLabel(24, 96_000))
    }

    private fun <T> assertNotNullValue(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
