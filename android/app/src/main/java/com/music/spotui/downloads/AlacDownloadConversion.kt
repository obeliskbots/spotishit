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

import android.util.Log
import com.music.spotui.lossless.AlacToFlac
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Stores extension downloads that arrive as ALAC in an MP4 file as FLAC with the same samples.
 *
 * It runs on the download's own worker thread after the transfer has passed its checks and
 * before the file is saved, so the save, the tags and cover written by the music folder, the
 * download record and the lossless check all see a FLAC file. The conversion is verified (see
 * [AlacToFlac]); when it fails for any reason the original ALAC file is saved as before.
 */
object AlacDownloadConversion {
    private const val TAG = "SpotishitDownloads"

    /** The outcome to save, and the codec it was converted from ("alac"), or null when unchanged. */
    class Converted(val outcome: DownloadOutcome, val convertedFrom: String?)

    /**
     * Converts the staged file of [outcome] to FLAC when it holds ALAC in MP4 and returns the
     * outcome that names the FLAC file and its format. Other files, and outcomes a provider has
     * already saved itself, are returned unchanged. [cancelled] is polled while converting; when
     * the download is stopped, the partial FLAC file is removed and the cancellation is rethrown.
     */
    fun toFlac(outcome: DownloadOutcome, title: String, cancelled: () -> Boolean): Converted {
        val unchanged = Converted(outcome, null)
        if (outcome.committed) return unchanged
        val staged = outcome.stagingFile ?: return unchanged
        if (!isMp4(staged)) return unchanged
        val folder = staged.parentFile ?: return unchanged
        val base = staged.name.substringBeforeLast('.')
        val target = File(folder, "$base.flac")
        val temp = try { File.createTempFile("convert-", ".flac.tmp", folder) } catch (_: java.io.IOException) { return unchanged }
        val sourceBytes = staged.length()
        val result = try {
            AlacToFlac.convert(staged, temp, cancelled)
        } catch (stopped: CancellationException) {
            temp.delete()
            throw stopped
        } catch (error: Exception) {
            temp.delete()
            Log.w(TAG, "'$title' kept as ALAC; FLAC conversion failed: ${error.javaClass.simpleName} ${error.message}")
            return unchanged
        }
        if (result == null) {
            temp.delete()
            return unchanged
        }
        if (cancelled()) {
            temp.delete()
            throw CancellationException("Conversion stopped")
        }
        try {
            java.nio.file.Files.move(temp.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.io.IOException) {
            temp.delete()
            Log.w(TAG, "'$title' kept as ALAC; the FLAC copy could not be moved into place")
            return unchanged
        }
        staged.delete()
        Log.i(
            TAG,
            "'$title' converted from ALAC to FLAC: ${result.bitsPerSample}-bit ${result.sampleRate} Hz, " +
                "${result.totalSamples} samples, $sourceBytes -> ${result.bytes} bytes " +
                "(${result.encodeMs} ms, verified in ${result.verifyMs} ms)",
        )
        val metadata = outcome.metadata.copy(
            mimeType = "audio/flac",
            container = "flac",
            codec = "flac",
            bitDepth = result.bitsPerSample,
            sampleRateHz = result.sampleRate,
            channels = result.channels,
            bitrateKbps = 0,
            qualityLabel = qualityLabel(result.bitsPerSample, result.sampleRate),
            lossless = true,
            contentLengthBytes = result.bytes,
        )
        return Converted(outcome.copy(stagingFile = target, metadata = metadata), "alac")
    }

    /** "FLAC 24-bit · 48 kHz", the label extensions use for FLAC downloads. */
    internal fun qualityLabel(bits: Int, rate: Int): String {
        val khz = String.format(Locale.US, "%.1f", rate / 1000.0).removeSuffix(".0")
        return "FLAC $bits-bit · $khz kHz"
    }

    /** True when [file] starts like an MP4 file (an `ftyp` box). */
    private fun isMp4(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(8)
            raf.length() >= 8 && raf.read(head) == 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp"
        }
    }.getOrDefault(false)
}
