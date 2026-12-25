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
package com.music.spotui.video

import android.app.Application
import com.metrolist.innertube.models.response.PlayerResponse.StreamingData.Format
import com.metrolist.music.utils.YTPlayerUtils.PictureOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The picture sizes of a video as one source, and the size it begins with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureSourceTest {
    private fun size(height: Int, bitrate: Int, codec: String = "avc1.640028", segmented: Boolean = true) = PictureOption(
        height,
        "https://r1.example.invalid/videoplayback?itag=$height&clen=1000",
        Format(
            itag = height, url = null, mimeType = "video/mp4; codecs=\"$codec\"", bitrate = bitrate * 2, width = height * 16 / 9,
            height = height, contentLength = 1_000L, quality = "", fps = 25, qualityLabel = "${height}p", averageBitrate = bitrate,
            audioQuality = null, approxDurationMs = "215500", audioSampleRate = null, audioChannels = null, loudnessDb = null,
            lastModified = null, signatureCipher = null, cipher = null, audioTrack = null,
            initRange = if (segmented) Format.ByteSpan(0L, 740L) else null,
            indexRange = if (segmented) Format.ByteSpan(741L, 1_240L) else null,
        ),
        emptyMap(),
    )

    private val sizes = listOf(size(1080, 2_500_000), size(720, 1_200_000), size(480, 600_000), size(144, 80_000))

    private fun starts(speed: Long) = PictureManifest.starts(sizes, speed).map { it.height }

    private fun start(speed: Long, vararg here: Int) =
        PictureManifest.start(sizes, speed) { url -> here.any { "itag=$it&" in url } }?.height

    @Test
    fun aConnectionDecidesWhichSizesMayBegin() {
        assertEquals("a usual connection", listOf(720, 1080), starts(8_000_000L))
        assertEquals("a fast one carries the largest at once", listOf(1080), starts(40_000_000L))
        assertEquals("a slow one", listOf(144, 480), starts(1_000_000L))
        assertEquals("too slow for any", listOf(144), starts(50_000L))
        assertTrue("one size leaves no choice", PictureManifest.starts(sizes.take(1), 8_000_000L).isEmpty())
    }

    @Test
    fun theSizeWhoseOpeningIsThereBegins() {
        assertEquals("nothing arrived yet", 720, start(8_000_000L))
        assertEquals("the server has only the largest at hand", 1080, start(8_000_000L, 1080))
        assertEquals("both arrived, so the one that is loaded soonest", 720, start(8_000_000L, 1080, 720))
        assertEquals("the largest is more than the connection carries", 144, start(1_000_000L, 1080))
    }

    @Test
    fun onlySizesTheManifestCanDescribeAreUsed() {
        val mixed = sizes + size(1440, 6_000_000, codec = "av01.0.12M.08") + size(360, 400_000, segmented = false)
        assertEquals(listOf(1080, 720, 480, 144), PictureManifest.usable(mixed).map { it.height })
    }

    @Test
    fun theManifestIsReadBack() {
        val manifest = requireNotNull(PictureManifest.of(sizes))
        assertEquals(215_500L, manifest.durationMs)
        val pictures = manifest.getPeriod(0).adaptationSets.single().representations
        assertEquals(listOf(1080, 720, 480, 144), pictures.map { it.format.height })
        assertEquals(listOf(2_500_000, 1_200_000, 600_000, 80_000), pictures.map { it.format.bitrate })
        assertEquals("https://r1.example.invalid/videoplayback?itag=1080&clen=1000", pictures.first().baseUrls.single().url)
        assertEquals(741L, pictures.first().indexUri!!.start)
        assertEquals(500L, pictures.first().indexUri!!.length)
    }

    @Test
    fun anOpeningAsksForItsShareOfTheFile() {
        val block = 64 * 1024
        assertEquals("47 of 200 s and a tenth more, in whole blocks", 5 * block, AudioOpening.openingBytes(1_200_000L, 200_000L, 45_000L))
        assertEquals("a short sound as a whole", 2 * block, AudioOpening.openingBytes(100_000L, 20_000L, 45_000L))
        assertEquals("an unknown length", block, AudioOpening.openingBytes(-1L, 200_000L, 45_000L))
    }

    @Test
    fun aVideoThatEndedBeforeTheMomentStartsWithItsMusic() {
        val timing = VersionTiming(offsetMs = 5_000L, songMs = 240_000L, videoMs = 100_000L, measured = true)
        assertEquals(timing, timing.startingAt(60_000L))
        val late = timing.startingAt(200_000L)
        assertEquals("the video's music starts at 5 s", 5_000L, 200_000L + late.offsetMs)
        assertTrue(!late.measured)
    }
}
