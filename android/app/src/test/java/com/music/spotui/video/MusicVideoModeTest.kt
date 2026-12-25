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

import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.music.utils.YTPlayerUtils
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicVideoModeTest {
    // ── Timing between the song and its video ──

    @Test
    fun aVideoWithAnIntroPlaysTheSongsMomentLater() {
        val timing = VersionTiming(offsetMs = 15_000L, songMs = 200_000L, videoMs = 230_000L, measured = true)
        assertEquals(25_000L, timing.toVideo(10_000L))
        assertEquals(10_000L, timing.toSong(25_000L))
        // The intro has no matching moment in the song: it maps to the song's start.
        assertEquals(0L, timing.toSong(5_000L))
        // Moments past the other version's end are held a second before it.
        assertEquals(229_000L, timing.toVideo(220_000L))
        assertEquals(199_000L, timing.toSong(229_500L))
    }

    @Test
    fun aVideoThatStartsInsideTheSongPlaysTheSongsMomentEarlier() {
        val timing = VersionTiming(offsetMs = -2_000L, songMs = 200_000L, videoMs = 198_000L, measured = true)
        assertEquals(0L, timing.toVideo(1_000L))
        assertEquals(48_000L, timing.toVideo(50_000L))
        assertEquals(50_000L, timing.toSong(48_000L))
    }

    @Test
    fun theSongsTimelineIsKeptOnlyWhenBothVersionsLineUp() {
        assertTrue(VersionTiming(120L, 200_000L, 230_000L, measured = true).sameTimeline)
        assertFalse(VersionTiming(15_000L, 200_000L, 230_000L, measured = true).sameTimeline)
        assertTrue(VersionTiming(0L, 200_000L, 203_000L, measured = false).sameTimeline)
        assertFalse(VersionTiming(0L, 200_000L, 260_000L, measured = false).sameTimeline)
        assertFalse(VersionTiming(0L, 0L, 203_000L, measured = false).sameTimeline)
    }

    @Test
    fun anotherRequestEndsVideoModeAndNothingIsTakenOverWithoutIt() {
        assertNull(MusicVideoMode.takeOver("spotify:track:any"))
    }

    // ── Measuring the offset ──

    private fun noise(size: Int, seed: Int): FloatArray {
        val random = Random(seed)
        return FloatArray(size) { random.nextFloat() }
    }

    @Test
    fun theOffsetOfAVideoWithAnIntroIsFound() {
        val song = noise(4_500, 1)
        // 15 s of an intro the song does not have, then the song.
        val video = noise(1_500, 2) + song.copyOf(3_000)
        assertEquals(15_000L, VersionAligner.offsetMs(song, video))
    }

    @Test
    fun theOffsetOfAVideoThatStartsInsideTheSongIsFound() {
        val song = noise(4_500, 3)
        val video = song.copyOfRange(200, 4_500)
        assertEquals(-2_000L, VersionAligner.offsetMs(song, video))
    }

    @Test
    fun unrelatedOpeningsGiveNoOffset() {
        assertNull(VersionAligner.offsetMs(noise(4_500, 4), noise(4_500, 5)))
        assertNull(VersionAligner.offsetMs(FloatArray(4_500) { 0.5f }, noise(4_500, 6)))
        assertNull(VersionAligner.offsetMs(FloatArray(0), noise(4_500, 7)))
        // The loudness of another verse can agree best; the moments where it rises must agree too.
        val loudness = VersionAligner.Correlation(-2_431, 0.69, -3_500, 3_500)
        assertNull(VersionAligner.offsetMs(loudness, VersionAligner.Correlation(-3_489, 0.61, -3_500, 3_500)))
        assertEquals(-24_310L, VersionAligner.offsetMs(loudness, VersionAligner.Correlation(-2_430, 0.61, -3_500, 3_500)))
    }

    @Test
    fun aMatchOnTheEdgeOfTheSearchedRangeIsNotTrusted() {
        val song = noise(4_500, 8)
        // The only overlap is the shortest one considered, at the largest shift searched.
        val shortest = (VersionAligner.MIN_OVERLAP_MS / VersionAligner.HOP_MS).toInt()
        val video = noise(shortest, 9) + song.copyOf(shortest)
        val correlation = VersionAligner.correlate(song, video)
        assertEquals(correlation.ceiling, correlation.lagHops)
        assertNull(VersionAligner.offsetMs(song, video))
    }

    @Test
    fun theFastCrossTermsMatchTheDirectSum() {
        val from = noise(37, 10)
        val to = noise(53, 11)
        val fast = VersionAligner.crossTerms(from, to)
        val direct = DoubleArray(from.size + to.size - 1) { index ->
            val lag = index - (from.size - 1)
            var sum = 0.0
            for (i in from.indices) {
                val j = i + lag
                if (j in to.indices) sum += from[i].toDouble() * to[j]
            }
            sum
        }
        assertArrayEquals(direct, fast, 1e-6)
    }

    @Test
    fun theEnvelopeIsTheRmsOfFourSteps() {
        val envelope = VersionAligner.envelope(DoubleArray(10) { 400.0 }, hopSamples = 100)
        assertEquals(7, envelope.size)
        envelope.forEach { assertEquals(2f, it, 0.0001f) }
        assertEquals(0, VersionAligner.envelope(DoubleArray(3), 100).size)
    }

    // ── Holding the picture to the sound ──

    @Test
    fun thePictureClosesSmallDriftsWithASmallSpeedChange() {
        assertEquals(1f, VideoClockRules.nudgedSpeed(20L, 1f), 0.0001f)
        assertEquals(0.95f, VideoClockRules.nudgedSpeed(50L, 1f), 0.0001f)
        assertEquals(0.90f, VideoClockRules.nudgedSpeed(200L, 1f), 0.0001f)
        assertEquals(1.06f, VideoClockRules.nudgedSpeed(-60L, 1f), 0.0001f)
        assertEquals(1.10f, VideoClockRules.nudgedSpeed(-300L, 1f), 0.0001f)
        assertEquals(1.26f, VideoClockRules.nudgedSpeed(-50L, 1.2f), 0.0001f)
    }

    @Test
    fun aPictureThatIsStillLoadingIsNotSentElsewhere() {
        fun move(drift: Long, ready: Boolean = true, jumped: Boolean = false, sinceSeek: Long = 60_000L) =
            VideoClockRules.move(drift, ready, jumped, sinceSeek)
        assertEquals(VideoClockRules.Move.FOLLOW, move(-300L))
        assertEquals(VideoClockRules.Move.SEEK, move(-600L))
        assertEquals("a seek was just made", VideoClockRules.Move.FOLLOW, move(-600L, sinceSeek = 500L))
        assertEquals("the sound went on meanwhile", VideoClockRules.Move.WAIT, move(-3_000L, ready = false, sinceSeek = 3_000L))
        assertEquals(VideoClockRules.Move.WAIT, move(-800L, ready = false, jumped = true, sinceSeek = 100L))
        assertEquals("the listener went far", VideoClockRules.Move.SEEK, move(-40_000L, ready = false, jumped = true, sinceSeek = 100L))
        assertEquals("nothing arrived for long", VideoClockRules.Move.SEEK, move(-9_000L, ready = false, sinceSeek = 11_000L))
        assertEquals("ahead, so it stands still", VideoClockRules.Move.HOLD, move(1_200L))
        assertEquals(VideoClockRules.Move.SEEK, move(9_000L))
        fun unmeasured(drift: Long) = VideoClockRules.move(drift, true, false, 60_000L, measured = false)
        assertEquals("its place in the song is an estimate", VideoClockRules.Move.FOLLOW, unmeasured(-3_000L))
        assertEquals(VideoClockRules.Move.SEEK, unmeasured(-5_000L))
    }

    @Test
    fun theSeekLeadFollowsHowLongSeeksTake() {
        assertEquals(310L, VideoClockRules.nextLead(250L, 400L))
        assertEquals(750L, VideoClockRules.nextLead(250L, 5_000L))
        assertEquals(150L, VideoClockRules.nextLead(250L, 0L))
        assertEquals(VideoClockRules.MAX_LEAD_MS, VideoClockRules.nextLead(VideoClockRules.MAX_LEAD_MS, VideoClockRules.MAX_LEAD_MS))
    }

    // ── Picture formats ──

    private fun format(itag: Int, mime: String, height: Int?, fps: Int = 30) = PlayerResponse.StreamingData.Format(
        itag = itag, url = "https://example.invalid/$itag", mimeType = mime, bitrate = 1_000_000,
        width = height?.let { it * 16 / 9 }, height = height, contentLength = null, quality = "", fps = fps,
        qualityLabel = height?.let { "${it}p" }, averageBitrate = null, audioQuality = null, approxDurationMs = null,
        audioSampleRate = null, audioChannels = null, loudnessDb = null, lastModified = null,
        signatureCipher = null, cipher = null, audioTrack = null,
    )

    private val formats = listOf(
        format(140, "audio/mp4; codecs=\"mp4a.40.2\"", null),
        format(137, "video/mp4; codecs=\"avc1.640028\"", 1080),
        format(248, "video/webm; codecs=\"vp9\"", 1080),
        format(399, "video/mp4; codecs=\"av01.0.08M.08\"", 1080),
        format(136, "video/mp4; codecs=\"avc1.4d401f\"", 720),
        format(135, "video/mp4; codecs=\"avc1.4d401e\"", 480),
        format(313, "video/webm; codecs=\"vp9\"", 2160),
    )

    @Test
    fun thePictureIsTheTallestH264WithinTheLimit() {
        assertEquals(137, YTPlayerUtils.pickVideoFormat(formats, 1080)?.itag)
        assertEquals(135, YTPlayerUtils.pickVideoFormat(formats, 480)?.itag)
        assertNull(YTPlayerUtils.pickVideoFormat(formats.take(1), 1080))
        val onlyAv1 = listOf(format(399, "video/mp4; codecs=\"av01.0.08M.08\"", 1080))
        assertEquals(399, YTPlayerUtils.pickVideoFormat(onlyAv1, 1080)?.itag)
    }

    @Test
    fun theQualityMenuOffersOnePictureForEachHeightTallestFirst() {
        assertEquals(listOf(313, 137, 136, 135), YTPlayerUtils.pictureLadder(formats).map { it.itag })
        assertTrue(YTPlayerUtils.pictureLadder(formats.take(1)).isEmpty())
    }
}
