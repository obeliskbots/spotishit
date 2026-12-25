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
package com.music.spotui.stream

import android.content.Context
import android.util.Log
import com.music.spotui.lossless.AlacReader
import com.music.spotui.lossless.FlacReader
import com.music.spotui.lossless.LosslessCheck
import com.music.spotui.lossless.LosslessVerdict
import com.music.spotui.plugin.host.dispatch.AudioQualityRank
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.plugin.host.dispatch.DownloadRank
import java.io.File
import java.io.RandomAccessFile

/**
 * Judges a downloaded file for the best-quality download search (Find the best quality at
 * Lossless). The format is read from the file itself (the FLAC or ALAC header, else what the
 * extension reports), and a lossless file is checked with [LosslessCheck.checkSavedFile]:
 *
 * - a file that the check finds was made from a lossy file ranks with compressed files;
 * - an upsampled file ranks at 44.1 kHz and a padded 24-bit file at 16 bits;
 * - only a 24-bit file at 176.4 kHz or more that the check confirms as high-resolution lossless
 *   is the best any source can deliver, which ends the search;
 * - with a lossless file the search does not wait for a source that takes no requests at the moment,
 *   and stops the transfer of a file that is too small for a higher format ([outweighed]).
 */
object DownloadQualityRank {
    private const val TAG = "SpotishitDownloads"
    private const val HEAD_BYTES = 64 * 1024

    /** What is known about one file. [verdict] is null when the file was not checked. */
    data class Facts(
        val lossless: Boolean,
        val bitDepth: Int,
        val sampleRateHz: Int,
        val verdict: LosslessVerdict.Kind?,
    )

    /** The rank of a file described by [facts]. */
    fun judge(facts: Facts): DownloadRank {
        val lossy = !facts.lossless || facts.verdict == LosslessVerdict.Kind.LOSSY_SOURCE
        if (lossy) return DownloadRank(AudioQualityRank.score(false, 0, facts.sampleRateHz), best = false)
        val bits = if (facts.verdict == LosslessVerdict.Kind.PADDED) minOf(facts.bitDepth, 16) else facts.bitDepth
        val rate = if (facts.verdict == LosslessVerdict.Kind.UPSAMPLED) minOf(facts.sampleRateHz, 44_100) else facts.sampleRateHz
        val best = facts.verdict == LosslessVerdict.Kind.HIRES_VERIFIED && AudioQualityRank.isTop(true, bits, rate)
        return DownloadRank(AudioQualityRank.score(true, bits, rate), best, enough = true)
    }

    /**
     * The rank for a Lossless download without the best-quality search: any lossless file ends the
     * search, and a compressed file is kept only until a lossless source sends a lossless one. Only
     * the file header (or what the extension reports) is read; the lossless check is not run.
     */
    fun firstLossless(outcome: DownloadOutcome): DownloadRank? {
        val file = outcome.stagingFile?.takeIf { it.isFile } ?: return null
        val lossless = DownloadFileCheck.lossless(file, outcome.metadata)
        if (!lossless) {
            runCatching {
                Log.i(TAG, "lossless download: ${outcome.providerId} sent compressed audio; kept as a fallback while the other lossless sources are asked")
            }
        }
        return DownloadRank(score = if (lossless) 1L else 0L, best = lossless)
    }

    /** Reads and judges the staged file of [outcome], or returns null when there is none. */
    fun read(context: Context, outcome: DownloadOutcome): DownloadRank? {
        val file = outcome.stagingFile?.takeIf { it.isFile } ?: return null
        val facts = facts(context, file, outcome)
        val rank = judge(facts).copy(outweighsBytes = outweighed(facts, file.length()))
        Log.i(
            TAG,
            "best-quality search: ${outcome.providerId} gave " +
                (if (facts.lossless) "lossless ${facts.bitDepth}-bit/${facts.sampleRateHz} Hz" else "compressed audio") +
                (facts.verdict?.let { ", check $it" } ?: "") + (if (rank.best) " (the highest quality)" else ""),
        )
        return rank
    }

    /**
     * The size up to which no other lossless file of the song has a higher format than one with [facts]
     * and [bytes]: 24 bits take about half as much again as 16, and the next higher sample rate nearly a
     * tenth more. A file that holds less than its format says is larger than its audio, so its size tells
     * nothing. The allowance covers the pictures and texts in the files.
     */
    internal fun outweighed(facts: Facts, bytes: Long): Long = when {
        !facts.lossless || facts.verdict in UNLIKE_THEIR_SIZE -> 0L
        facts.bitDepth <= 16 -> bytes * 115 / 100
        else -> bytes * 102 / 100
    }

    private val UNLIKE_THEIR_SIZE = setOf(
        LosslessVerdict.Kind.LOSSY_SOURCE, LosslessVerdict.Kind.PADDED, LosslessVerdict.Kind.UPSAMPLED,
    )

    private fun facts(context: Context, file: File, outcome: DownloadOutcome): Facts {
        val metadata = outcome.metadata
        if (!DownloadFileCheck.lossless(file, metadata)) {
            return Facts(lossless = false, bitDepth = 0, sampleRateHz = metadata.sampleRateHz, verdict = null)
        }
        val info = runCatching {
            RandomAccessFile(file, "r").use { input ->
                val head = ByteArray(minOf(input.length(), HEAD_BYTES.toLong()).toInt())
                input.readFully(head)
                FlacReader.streamInfo(head, head.size) ?: AlacReader.streamInfo(head, head.size)
            }
        }.getOrNull()
        val verdict = if (info != null) LosslessCheck.checkSavedFile(context, file.absolutePath)?.kind else null
        return Facts(
            lossless = true,
            bitDepth = info?.bitsPerSample?.takeIf { it > 0 } ?: metadata.bitDepth,
            sampleRateHz = info?.sampleRate?.takeIf { it > 0 } ?: metadata.sampleRateHz,
            verdict = verdict,
        )
    }
}
