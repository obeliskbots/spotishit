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

/** Decodes FLAC or ALAC bytes and runs the lossless check on them (see [SpectrumCheck] and [LosslessVerdict]). */
object LosslessAnalysis {

    /** The verdict with the measurements it was based on; [report] is null when nothing could be decoded. */
    class Result(
        val verdict: LosslessVerdict,
        val report: SpectrumCheck.Report?,
        val info: FlacReader.StreamInfo?,
    )

    /**
     * Checks the FLAC audio in `bytes[from, length)`. [info] is the stream description when it is
     * known from elsewhere; otherwise it is read from the start of [bytes]. The first [skipSeconds]
     * of decoded audio are passed over (intros are often quiet), and at most [maxSeconds] are measured.
     */
    fun analyse(
        bytes: ByteArray,
        length: Int,
        skipSeconds: Double,
        maxSeconds: Double,
        info: FlacReader.StreamInfo? = null,
        from: Int = 0,
        cancelled: () -> Boolean = { false },
    ): Result {
        val stream = info ?: FlacReader.streamInfo(bytes, length)
        var accumulator: SpectrumCheck.Accumulator? = null
        var decoded = 0L
        var skip = 0L
        var limit = 0L
        FlacReader.decode(bytes, from, length, stream) { frame ->
            if (cancelled()) return@decode false
            val acc = accumulator ?: SpectrumCheck.Accumulator(
                sampleRate = frame.sampleRate,
                channels = frame.samples.size,
                bitsPerSample = frame.bitsPerSample,
            ).also {
                accumulator = it
                skip = (skipSeconds * frame.sampleRate).toLong()
                limit = skip + (maxSeconds * frame.sampleRate).toLong()
            }
            if (frame.sampleRate != acc.sampleRate || frame.samples.size != acc.channels) return@decode true
            if (decoded >= skip) acc.add(frame.samples, frame.blockSize)
            decoded += frame.blockSize
            decoded < limit && !acc.full
        }
        val acc = accumulator ?: return Result(LosslessVerdict.unreadable(), null, stream)
        val report = acc.report()
        return Result(LosslessVerdict.of(report), report, stream)
    }

    /**
     * Checks FLAC audio read incrementally from [readNext], keeping only a bounded window in
     * memory while producing the same [Result] as [analyse] over the full byte stretch.
     */
    fun analyseChunked(
        skipSeconds: Double,
        maxSeconds: Double,
        info: FlacReader.StreamInfo?,
        readNext: (ByteArray, Int, Int) -> Int,
        cancelled: () -> Boolean = { false },
    ): Result {
        var accumulator: SpectrumCheck.Accumulator? = null
        var decoded = 0L
        var skip = 0L
        var limit = 0L
        FlacReader.decodeChunked(info, readNext = readNext) { frame ->
            if (cancelled()) return@decodeChunked false
            val acc = accumulator ?: SpectrumCheck.Accumulator(
                sampleRate = frame.sampleRate,
                channels = frame.samples.size,
                bitsPerSample = frame.bitsPerSample,
            ).also {
                accumulator = it
                skip = (skipSeconds * frame.sampleRate).toLong()
                limit = skip + (maxSeconds * frame.sampleRate).toLong()
            }
            if (frame.sampleRate != acc.sampleRate || frame.samples.size != acc.channels) return@decodeChunked true
            if (decoded >= skip) acc.add(frame.samples, frame.blockSize)
            decoded += frame.blockSize
            decoded < limit && !acc.full
        }
        val acc = accumulator ?: return Result(LosslessVerdict.unreadable(), null, info)
        val report = acc.report()
        return Result(LosslessVerdict.of(report), report, info)
    }

    /**
     * Checks the ALAC audio of the MP4 in [file], whose stream description is [info] and whose
     * configuration is [config]. The first [skipSeconds] of decoded audio are passed over and at
     * most [maxSeconds] are measured, like [analyse] does for FLAC.
     */
    internal fun analyseAlac(
        file: SlidingBytes,
        config: AlacReader.Config?,
        info: FlacReader.StreamInfo?,
        skipSeconds: Double = 0.0,
        maxSeconds: Double = 40.0,
    ): Result {
        if (config == null) return Result(LosslessVerdict.unreadable(), null, info)
        var accumulator: SpectrumCheck.Accumulator? = null
        var decoded = 0L
        var skip = 0L
        var limit = 0L
        AlacReader.decode(file, config) { frame ->
            val acc = accumulator ?: SpectrumCheck.Accumulator(
                sampleRate = frame.sampleRate,
                channels = frame.samples.size,
                bitsPerSample = frame.bitsPerSample,
            ).also {
                accumulator = it
                skip = (skipSeconds * frame.sampleRate).toLong()
                limit = skip + (maxSeconds * frame.sampleRate).toLong()
            }
            if (frame.sampleRate != acc.sampleRate || frame.samples.size != acc.channels) return@decode true
            if (decoded >= skip) acc.add(frame.samples, frame.blockSize)
            decoded += frame.blockSize
            decoded < limit && !acc.full
        }
        val acc = accumulator ?: return Result(LosslessVerdict.unreadable(), null, info)
        val report = acc.report()
        return Result(LosslessVerdict.of(report), report, info)
    }
}
