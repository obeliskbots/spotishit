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

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.google.common.collect.ImmutableList
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.music.utils.YTPlayerUtils
import java.util.Locale

/**
 * Describes the picture sizes of one video as a single source, so the player can start with the
 * size the connection carries and change it while the video plays.
 */
@OptIn(UnstableApi::class)
internal object PictureManifest {
    /** The sizes of [options] that can be played as one source: H.264 pictures whose parts are known. */
    fun usable(options: List<YTPlayerUtils.PictureOption>): List<YTPlayerUtils.PictureOption> = options.filter {
        "avc1" in it.format.mimeType && it.format.initRange != null && it.format.indexRange != null && it.format.bitrate > 0
    }

    /** The share of a connection that a picture may take, and the part of it while a listener waits for the first frame. */
    private const val FRACTION = AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION
    private const val WAITING_SHARE = 4

    /** The average bitrate of [format], since the buffer evens out the peaks. */
    fun bitrate(format: PlayerResponse.StreamingData.Format): Int = format.averageBitrate?.takeIf { it > 0 } ?: format.bitrate

    /**
     * The sizes of [options] a player may begin with on a connection of [speed] bits per second:
     * the one that is loaded soonest, and the largest that can be kept up. A media server answers
     * for a file that is asked for often at once and may need seconds for another, so the opening
     * of both is requested.
     */
    fun starts(options: List<YTPlayerUtils.PictureOption>, speed: Long = VideoBandwidth.speed()): List<YTPlayerUtils.PictureOption> {
        val sizes = usable(options).sortedByDescending { bitrate(it.format) }
        if (sizes.size < 2) return emptyList()
        return listOf(within(sizes, speed * FRACTION / WAITING_SHARE), within(sizes, speed * FRACTION)).distinct()
    }

    /**
     * The size of [options] to begin with: of those whose opening is [here] and that can be kept up,
     * the one that is loaded soonest, and without any the first of [starts].
     */
    fun start(options: List<YTPlayerUtils.PictureOption>, speed: Long = VideoBandwidth.speed(), here: (String) -> Boolean): YTPlayerUtils.PictureOption? {
        val ready = usable(options).filter { bitrate(it.format) <= speed * FRACTION && here(it.url) }.sortedByDescending { bitrate(it.format) }
        return if (ready.isEmpty()) starts(options, speed).firstOrNull() else within(ready, speed * FRACTION / WAITING_SHARE)
    }

    /** The largest of [sizes], which are ordered by bitrate, with at most [most] bits per second, or the smallest. */
    private fun within(sizes: List<YTPlayerUtils.PictureOption>, most: Float) =
        sizes.firstOrNull { bitrate(it.format) <= most } ?: sizes.last()

    /** The manifest of [options], which [usable] returned, or null when it cannot be made. */
    fun of(options: List<YTPlayerUtils.PictureOption>): DashManifest? = runCatching {
        DashManifestParser().parse(Uri.EMPTY, text(options).byteInputStream())
    }.getOrNull()

    /** The text of the manifest. */
    fun text(options: List<YTPlayerUtils.PictureOption>): String {
        val lengthMs = options.maxOf { it.format.approxDurationMs?.toLongOrNull() ?: 0L }
        return buildString {
            append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" ")
            append("mediaPresentationDuration=\"PT").append(String.format(Locale.ROOT, "%.3f", lengthMs / 1000.0)).append("S\">")
            append("<Period><AdaptationSet contentType=\"video\" mimeType=\"video/mp4\">")
            for (option in options) {
                val format = option.format
                val init = requireNotNull(format.initRange)
                val index = requireNotNull(format.indexRange)
                append("<Representation id=\"").append(format.itag)
                val mime = format.mimeType.orEmpty()
                val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').ifEmpty {
                    mime.substringAfter("codecs=", "").substringBefore(';').trim().trim('"')
                }
                append("\" codecs=\"").append(codec)
                append("\" bandwidth=\"").append(bitrate(format))
                append("\" width=\"").append(format.width ?: 0).append("\" height=\"").append(option.height).append("\">")
                append("<BaseURL>").append(option.url.replace("&", "&amp;")).append("</BaseURL>")
                append("<SegmentBase indexRange=\"").append(index.start).append('-').append(index.end).append("\">")
                append("<Initialization range=\"").append(init.start).append('-').append(init.end).append("\"/>")
                append("</SegmentBase></Representation>")
            }
            append("</AdaptationSet></Period></MPD>")
        }
    }
}

/**
 * Chooses the picture's size by what the connection carries. While a listener waits for a frame the
 * size with [startBitrate] is taken, so the picture is there sooner; the following parts come in
 * the full size as soon as a few seconds are loaded.
 */
@OptIn(UnstableApi::class)
internal class PictureSelection : AdaptiveTrackSelection.Factory(
    SHARPEN_AFTER_MS,
    AdaptiveTrackSelection.DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
    AdaptiveTrackSelection.DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
    AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION,
) {
    /** The bitrate of the size to begin with, or 0 when nobody waits for a frame. */
    @Volatile
    var startBitrate = 0

    override fun createAdaptiveTrackSelection(
        group: TrackGroup,
        tracks: IntArray,
        type: Int,
        bandwidthMeter: BandwidthMeter,
        adaptationCheckpoints: ImmutableList<AdaptiveTrackSelection.AdaptationCheckpoint>,
    ): AdaptiveTrackSelection =
        super.createAdaptiveTrackSelection(group, tracks, type, Expected(bandwidthMeter), adaptationCheckpoints)

    private inner class Expected(private val measured: BandwidthMeter) : BandwidthMeter by measured {
        override fun getBitrateEstimate(): Long =
            startBitrate.takeIf { it > 0 }?.let { (it / AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION).toLong() + 1_000L }
                ?: measured.bitrateEstimate

        override fun getTimeToFirstByteEstimateUs(): Long = measured.timeToFirstByteEstimateUs
    }

    private companion object {
        /** A larger picture follows once this much is loaded. */
        const val SHARPEN_AFTER_MS = 5_000
    }
}

/**
 * Keeps up to 40 seconds of the picture loaded, or only the next few while [onlyNext] says that the
 * picture will move to another moment. The seconds since the last full frame are kept as well: a
 * video is decoded from there, so a small correction stays inside what is loaded.
 */
@OptIn(UnstableApi::class)
internal class PictureBuffering(private val onlyNext: () -> Boolean) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    MIN_MS, MIN_MS, MAX_MS, MAX_MS, START_MS, START_MS, RESTART_MS, RESTART_MS,
    DEFAULT_TARGET_BUFFER_BYTES, DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS, DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    BACK_MS, /* retainBackBufferFromKeyframe = */ true,
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        super.shouldContinueLoading(parameters) && (parameters.bufferedDurationUs < NEXT_US || !onlyNext())

    private companion object {
        const val MIN_MS = 15_000
        const val MAX_MS = 40_000
        const val START_MS = 800
        const val RESTART_MS = 1_500
        const val BACK_MS = 3_000
        const val NEXT_US = 2_000_000L
    }
}

/**
 * How fast the connection delivers video. The picture player measures it from what it reads; before
 * its first picture the reading of the openings tells it, and without either the tallest picture is
 * expected to fit.
 */
@OptIn(UnstableApi::class)
internal object VideoBandwidth {
    /** What a connection is taken to carry before anything was measured, in bits per second. */
    private const val UNKNOWN_BITRATE = 8_000_000L

    /** Reads shorter than this say little about a connection. */
    private const val LEAST_BYTES = 200_000L

    private var readers = 0
    private var begunAt = 0L
    private var bytes = 0L
    private var measured = 0L
    private var meter: DefaultBandwidthMeter? = null

    /** Runs [read] and counts what it read; reads that overlap count together. */
    fun reading(read: () -> ByteArray): ByteArray {
        synchronized(this) {
            if (readers++ == 0) {
                begunAt = SystemClock.elapsedRealtime()
                bytes = 0L
            }
        }
        var size = 0
        try {
            return read().also { size = it.size }
        } finally {
            synchronized(this) {
                bytes += size
                val tookMs = SystemClock.elapsedRealtime() - begunAt
                if (--readers == 0 && bytes >= LEAST_BYTES && tookMs > 0L) measured = bytes * 8_000L / tookMs
            }
        }
    }

    /** What the connection carries as far as it is known, in bits per second. */
    @Synchronized
    fun speed(): Long = meter?.bitrateEstimate ?: measured.takeIf { it > 0L } ?: UNKNOWN_BITRATE

    /** The meter shared by every picture player, so what one video showed serves the next. */
    fun meter(context: Context): DefaultBandwidthMeter = synchronized(this) {
        meter ?: DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(measured.takeIf { it > 0L } ?: UNKNOWN_BITRATE)
            .build()
            .also { meter = it }
    }
}
