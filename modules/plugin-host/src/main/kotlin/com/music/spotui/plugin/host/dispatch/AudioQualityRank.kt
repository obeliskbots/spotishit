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

import com.music.spotui.plugin.api.v1.AudioMetadata

/**
 * Compares audio formats for the best-quality search: lossless audio ranks above compressed
 * audio, then a higher bit depth, then a higher sample rate. The highest format any source
 * delivers is 24-bit audio at 176.4 kHz or more; an answer in that format cannot be beaten.
 */
object AudioQualityRank {
    /** Bit depth of the highest format. */
    const val TOP_BIT_DEPTH: Int = 24

    /** Lowest sample rate of the highest format, in Hz. */
    const val TOP_SAMPLE_RATE_HZ: Int = 176_400

    /** A number that grows with the quality of the format described by the arguments. */
    fun score(lossless: Boolean, bitDepth: Int, sampleRateHz: Int): Long =
        (if (lossless) 1_000_000_000_000L else 0L) +
            bitDepth.coerceIn(0, 64).toLong() * 10_000_000L +
            sampleRateHz.coerceIn(0, 9_999_999).toLong()

    /** [score] of the format an extension reports for a stream or a file. */
    fun score(audio: AudioMetadata): Long = score(audio.lossless, audio.bitDepth, audio.sampleRateHz)

    /** True for the highest format. */
    fun isTop(lossless: Boolean, bitDepth: Int, sampleRateHz: Int): Boolean =
        lossless && bitDepth >= TOP_BIT_DEPTH && sampleRateHz >= TOP_SAMPLE_RATE_HZ

    /** True when an extension reports the highest format. */
    fun isTop(audio: AudioMetadata): Boolean = isTop(audio.lossless, audio.bitDepth, audio.sampleRateHz)
}

/**
 * How the application judged one downloaded file in the best-quality search: a [score] (higher is
 * better, see [AudioQualityRank]) and whether the file is the [best] any source can deliver, which
 * ends the search. With a file that is good [enough] the other sources are still asked, but none is
 * waited for. No file of [outweighsBytes] or less can be better, so that its transfer is stopped as
 * soon as its size is known.
 */
data class DownloadRank(val score: Long, val best: Boolean, val enough: Boolean = best, val outweighsBytes: Long = 0L)
