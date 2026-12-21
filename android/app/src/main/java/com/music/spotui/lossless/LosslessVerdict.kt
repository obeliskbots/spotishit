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

import java.util.Locale

/**
 * The outcome of the lossless check for one file, with the short label shown next to the playing
 * format and the longer explanation shown in Stats for nerds.
 *
 * The rules are deliberately cautious. A steep cut-off below 19.6 kHz is a lossy encoder's low-pass
 * filter: no recording or mastering chain applies one there. Between 19.6 and 21.2 kHz both a
 * high-bitrate lossy file (320 kbps MP3 cuts at about 20.5 kHz) and the filter of a sample-rate
 * conversion leave the same mark, so the file is reported as unconfirmed rather than lossy.
 *
 * A file is verified only on positive evidence: content up to the top of the band that is not
 * noise, no sharp step below 20.5 kHz even when something quieter fills the band above it, and at
 * least [CONFIRM_WINDOWS] loud windows of audio. The format of the file plays no part; a FLAC
 * file made from a lossy one is judged by its audio like any other.
 */
data class LosslessVerdict(
    val kind: Kind,
    /** A few words for the format line in Now Playing. */
    val label: String,
    /** One or two sentences for Stats for nerds. */
    val detail: String,
    val cutoffHz: Int? = null,
    val topHz: Int = 0,
    val usedBits: Int = 0,
) {
    enum class Kind {
        /** Content reaches the top of the CD band with no lossy cut-off. */
        VERIFIED,

        /** A high-resolution file with content above the CD band. */
        HIRES_VERIFIED,

        /** A steep cut-off that a lossy encoder leaves. */
        LOSSY_SOURCE,

        /** A high-resolution file with nothing above 22 to 24 kHz. */
        UPSAMPLED,

        /** A 24-bit file whose samples use only 16 bits. */
        PADDED,

        /** The measurements fit both an original and a converted file. */
        UNSURE,

        /** Too little audible material to measure. */
        TOO_QUIET,

        /** No FLAC or ALAC frames could be decoded from the available bytes. */
        UNREADABLE,
    }

    /** True for results that say the file is not what its format suggests. */
    val warning: Boolean get() = kind == Kind.LOSSY_SOURCE || kind == Kind.UPSAMPLED || kind == Kind.PADDED

    /** True for results that confirm the file holds what its format says. */
    val verified: Boolean get() = kind == Kind.VERIFIED || kind == Kind.HIRES_VERIFIED

    /**
     * One or two words for the format line in Now Playing, or null for results not worth showing
     * there. Every finished check of enough audio gets a word, so the listener sees whether the
     * file was verified, found to come from a lossy file, or could not be confirmed either way.
     */
    val badge: String?
        get() = when (kind) {
            Kind.VERIFIED -> "Lossless verified"
            Kind.HIRES_VERIFIED -> "Hi-Res verified"
            Kind.LOSSY_SOURCE -> "Lossy source"
            Kind.UPSAMPLED -> "Upsampled"
            Kind.PADDED -> "16-bit audio"
            Kind.UNSURE -> "Not confirmed"
            else -> null
        }

    companion object {
        /** Cut-offs below this are lossy encoders' filters, in Hz. */
        const val LOSSY_BELOW_HZ = 19_600

        /** Content at or above this counts as the full CD band, in Hz. */
        const val FULL_BAND_HZ = 21_200

        /** Content above this in a high-resolution file is beyond what 44.1 or 48 kHz audio holds, in Hz. */
        const val HIRES_ABOVE_HZ = 24_500

        /** Fewest loud windows (about 6 seconds of audio) needed for a result. */
        const val MIN_LOUD_WINDOWS = 60

        /**
         * Fewest loud windows (about 11 seconds of audio) needed to verify a file. With less, a
         * file without a lossy cut-off is reported as not confirmed.
         */
        const val CONFIRM_WINDOWS = 120

        /**
         * True when [result] might change with more audio: too little was measured for a result,
         * or for more than [Kind.UNSURE]. The check then tries again once more audio is available.
         */
        fun wantsMoreAudio(result: LosslessAnalysis.Result): Boolean {
            val kind = result.verdict.kind
            if (kind == Kind.TOO_QUIET || kind == Kind.UNREADABLE) return true
            val windows = result.report?.loudWindows ?: return true
            return kind == Kind.UNSURE && windows < CONFIRM_WINDOWS
        }

        fun unreadable() = LosslessVerdict(
            Kind.UNREADABLE,
            label = "",
            detail = "The file could not be read for the check.",
        )

        /** Classifies [report]. */
        fun of(report: SpectrumCheck.Report): LosslessVerdict {
            if (report.usedBits == 0 || report.loudWindows < MIN_LOUD_WINDOWS) {
                return LosslessVerdict(
                    Kind.TOO_QUIET,
                    label = "Not checked",
                    detail = "Too little audible audio was available to check.",
                    usedBits = report.usedBits,
                )
            }
            val hires = report.sampleRate > 50_000
            val padded = report.bitsPerSample >= 20 && report.usedBits <= 16
            val paddedNote = if (padded) " Its samples also use only ${report.usedBits} of ${report.bitsPerSample} bits." else ""
            val cutoff = report.cutoffHz
            if (cutoff != null && cutoff < LOSSY_BELOW_HZ) {
                return LosslessVerdict(
                    Kind.LOSSY_SOURCE,
                    label = "Likely from a lossy file",
                    detail = "Nothing above ${khz(cutoff)} kHz: the audio stops sharply (${report.cliffDb.toInt()} dB) " +
                        "where ${encoderHint(cutoff)} cuts it off. It was most likely decoded from a lossy file " +
                        "before it was stored as ${if (hires) "high-resolution " else ""}lossless audio.$paddedNote",
                    cutoffHz = cutoff,
                    topHz = report.topHz,
                    usedBits = report.usedBits,
                )
            }
            if (hires) {
                if (cutoff != null && cutoff < HIRES_ABOVE_HZ) {
                    return LosslessVerdict(
                        Kind.UPSAMPLED,
                        label = "Upsampled",
                        detail = "A ${khz(report.sampleRate)} kHz file with nothing above ${khz(cutoff)} kHz: it was " +
                            "converted from 44.1 or 48 kHz audio, so it holds no more than CD quality.$paddedNote",
                        cutoffHz = cutoff,
                        topHz = report.topHz,
                        usedBits = report.usedBits,
                    )
                }
                if (padded) return padded(report)
                if (report.topHz >= HIRES_ABOVE_HZ) {
                    if (report.loudWindows < CONFIRM_WINDOWS) return tooLittle(report, report.topHz)
                    return LosslessVerdict(
                        Kind.HIRES_VERIFIED,
                        label = "Hi-Res verified",
                        detail = "Content reaches ${khz(report.topHz)} kHz, above what 44.1 or 48 kHz audio can hold, " +
                            "with no lossy cut-off.",
                        topHz = report.topHz,
                        usedBits = report.usedBits,
                    )
                }
                return LosslessVerdict(
                    Kind.UNSURE,
                    label = "Not confirmed",
                    detail = "No lossy cut-off, but little content above ${khz(report.topHz)} kHz, so the extra " +
                        "resolution could not be confirmed.",
                    topHz = report.topHz,
                    usedBits = report.usedBits,
                )
            }
            if (padded) return padded(report)
            if (cutoff != null && cutoff < FULL_BAND_HZ) {
                return LosslessVerdict(
                    Kind.UNSURE,
                    label = "Not confirmed",
                    detail = "The audio stops sharply at ${khz(cutoff)} kHz. A 320 kbps lossy file and the filter " +
                        "used when a master is converted to 44.1 kHz both do this, so the check cannot tell them apart.",
                    cutoffHz = cutoff,
                    topHz = report.topHz,
                    usedBits = report.usedBits,
                )
            }
            val top = maxOf(report.topHz, cutoff ?: 0)
            val step = report.stepHz
            if (top >= FULL_BAND_HZ - 700 && step != null) {
                return LosslessVerdict(
                    Kind.UNSURE,
                    label = "Not confirmed",
                    detail = "The level falls sharply (${report.stepDb.toInt()} dB) at ${khz(step)} kHz, where " +
                        "${encoderHint(step)} cuts it off, and only quieter content follows. That content can " +
                        "come from clipping or added noise after a lossy file was decoded, so the file is not confirmed.",
                    topHz = top,
                    usedBits = report.usedBits,
                )
            }
            if (top >= FULL_BAND_HZ - 700) {
                if (report.loudWindows < CONFIRM_WINDOWS) return tooLittle(report, top)
                return LosslessVerdict(
                    Kind.VERIFIED,
                    label = "Lossless verified",
                    detail = "Content reaches ${khz(top)} kHz with no lossy cut-off.",
                    cutoffHz = cutoff,
                    topHz = top,
                    usedBits = report.usedBits,
                )
            }
            val noise = report.noiseFromHz
            return LosslessVerdict(
                Kind.UNSURE,
                label = "Not confirmed",
                detail = if (noise != null) {
                    "No lossy cut-off was found, but above ${khz(noise)} kHz there is only noise that rises toward " +
                        "the top of the band, like the shaped dither added when audio is reduced to " +
                        "${report.bitsPerSample} bits, so the file could not be confirmed."
                } else {
                    "No lossy cut-off, but the recording has little content above ${khz(top)} kHz to judge by."
                },
                topHz = top,
                usedBits = report.usedBits,
            )
        }

        private fun tooLittle(report: SpectrumCheck.Report, top: Int): LosslessVerdict {
            val seconds = report.loudWindows * (SpectrumCheck.fftSize(report.sampleRate) / 2) / report.sampleRate
            return LosslessVerdict(
                Kind.UNSURE,
                label = "Not confirmed",
                detail = "Content reaches ${khz(top)} kHz with no lossy cut-off, but only about $seconds seconds of " +
                    "audio could be measured, too little to confirm the file.",
                topHz = top,
                usedBits = report.usedBits,
            )
        }

        private fun padded(report: SpectrumCheck.Report) = LosslessVerdict(
            Kind.PADDED,
            label = "16-bit audio",
            detail = "A ${report.bitsPerSample}-bit file whose samples use only ${report.usedBits} bits: it was " +
                "made from 16-bit audio and holds no more than CD quality.",
            topHz = report.topHz,
            usedBits = report.usedBits,
        )

        private fun encoderHint(cutoff: Int): String = when {
            cutoff < 15_500 -> "a low-bitrate lossy encoder (about 96 kbps or less)"
            cutoff < 17_200 -> "a lossy encoder at about 128 kbps"
            cutoff < LOSSY_BELOW_HZ -> "a lossy encoder at about 160 to 256 kbps"
            else -> "a lossy encoder at about 320 kbps"
        }

        internal fun khz(hz: Int): String {
            val text = String.format(Locale.ROOT, "%.1f", hz / 1000.0)
            return if (text.endsWith(".0")) text.dropLast(2) else text
        }
    }
}
