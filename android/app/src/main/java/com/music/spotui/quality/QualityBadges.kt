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
package com.music.spotui.quality

import com.music.spotui.lossless.LosslessVerdict
import java.util.Locale

/**
 * The quality word Now Playing shows beside the source: one of a few tiers instead of codec,
 * container, bit depth and sample rate, which stay in Stats for nerds.
 */
enum class QualityTier(val label: String) {
    /** Lossless audio above CD resolution (more than 16 bits or more than 48 kHz). */
    HI_RES("Hi-Res Lossless"),

    /** Lossless audio at CD resolution. */
    LOSSLESS("Lossless"),

    /** A Dolby Atmos stream. */
    ATMOS("Dolby Atmos"),

    /** Lossy audio at a bitrate where it is hard to tell apart from the original. */
    HIGH("High quality"),

    /** Lossy audio below that, for example the 128 kbps some sources have of a song. */
    NORMAL("Normal quality"),

    /** The bitrate is unknown or very low; the badge then names only the source. */
    NONE(""),
}

/** Turns what the player decodes, and the lossless check's result, into a [QualityTier]. */
object QualityBadges {
    /**
     * Lossy codecs at or above this bitrate are [QualityTier.HIGH], in kbps. A file encoded at
     * 256 kbps with a variable bitrate reports an average a little below that.
     */
    const val HIGH_KBPS = 240

    /** Opus reaches the same quality at a lower bitrate, in kbps. */
    const val HIGH_OPUS_KBPS = 160

    /** Lossy audio from this bitrate up to the limits above is [QualityTier.NORMAL], in kbps. */
    const val NORMAL_KBPS = 96

    /**
     * A lossless file made from a lossy one is [QualityTier.HIGH] when the lossy encoder's cut-off
     * is at or above this, in Hz: encoders keep content this high from about 192 kbps upwards.
     */
    const val HIGH_CUTOFF_HZ = 18_500

    /**
     * The tier for a decoded format. [sample] is the sample MIME type, or null when the format is
     * not known yet; [fallback] is the quality text the source gave (for example an extension's
     * "FLAC 24-bit" or the built-in streamer's "Very high"), used only then.
     *
     * A finished lossless check corrects the claim: audio made from a lossy file takes the tier of
     * that lossy file ([QualityTier.HIGH] when its cut-off reaches [HIGH_CUTOFF_HZ], otherwise
     * none), and a high-resolution file without high-resolution content counts as
     * [QualityTier.LOSSLESS].
     *
     * [lossyStream] states that the source delivers lossy audio (see [isLossyStream]). Such audio
     * can reach the player decoded, as PCM or FLAC, and is then never a lossless tier.
     */
    fun tier(
        sample: String?,
        bits: Int,
        rate: Int,
        kbps: Int,
        fallback: String?,
        verdict: LosslessVerdict?,
        lossyStream: Boolean = false,
    ): QualityTier {
        val base = if (sample.isNullOrBlank()) fromText(fallback) else fromFormat(sample.lowercase(Locale.ROOT), bits, rate, kbps, fallback)
        if (base != QualityTier.HI_RES && base != QualityTier.LOSSLESS) return base
        if (lossyStream) return QualityTier.NONE
        return when (verdict?.kind) {
            LosslessVerdict.Kind.LOSSY_SOURCE ->
                if ((verdict.cutoffHz ?: 0) >= HIGH_CUTOFF_HZ) QualityTier.HIGH else QualityTier.NONE
            LosslessVerdict.Kind.UPSAMPLED, LosslessVerdict.Kind.PADDED -> QualityTier.LOSSLESS
            LosslessVerdict.Kind.HIRES_VERIFIED -> QualityTier.HI_RES
            else -> base
        }
    }

    /**
     * True when what plays from [source] was decoded from a lossy stream, whatever its container:
     * the built-in Direct source, whose replay copies are PCM files until they are compressed,
     * [replayCopy] (the playback cache's copy of the current song), and a download that was
     * [savedFromLossy].
     */
    fun isLossyStream(source: String, replayCopy: Boolean, savedFromLossy: Boolean): Boolean =
        source == DIRECT || (source == DOWNLOADED && (replayCopy || savedFromLossy))

    /** The source name of the built-in Direct provider and of a song played from its download. */
    private const val DIRECT = "Direct"
    private const val DOWNLOADED = "Downloaded"

    /**
     * The lossless check's mark beside [tier]: [QualityMark.VERIFIED] when the check confirmed a
     * lossless tier, [QualityMark.LOSSY] when it found a lossy source (the tier is then
     * [QualityTier.HIGH] or [QualityTier.NONE]), otherwise [QualityMark.NONE].
     */
    fun mark(tier: QualityTier, verdict: LosslessVerdict?): QualityMark = when {
        (tier == QualityTier.LOSSLESS || tier == QualityTier.HI_RES) && verdict?.verified == true -> QualityMark.VERIFIED
        (tier == QualityTier.NONE || tier == QualityTier.HIGH) && verdict?.kind == LosslessVerdict.Kind.LOSSY_SOURCE -> QualityMark.LOSSY
        else -> QualityMark.NONE
    }

    private fun fromFormat(sample: String, bits: Int, rate: Int, kbps: Int, fallback: String?): QualityTier = when (sample) {
        "audio/flac", "audio/alac", "audio/raw", "audio/wav" -> when {
            bits > 16 || rate > 48_000 -> QualityTier.HI_RES
            // The player could not tell the bit depth: the source's own words decide whether the
            // file is above CD resolution (for example an extension's "ALAC 24-bit · 48 kHz").
            bits <= 0 && fromText(fallback) == QualityTier.HI_RES -> QualityTier.HI_RES
            else -> QualityTier.LOSSLESS
        }
        "audio/eac3-joc" -> QualityTier.ATMOS
        // A lossy format without a bitrate: the source's own words decide, never more than High.
        else -> if (kbps > 0) {
            fromBitrate(kbps, if (sample == "audio/opus") HIGH_OPUS_KBPS else HIGH_KBPS)
        } else {
            fromText(fallback).takeIf { it == QualityTier.HIGH || it == QualityTier.NORMAL } ?: QualityTier.NONE
        }
    }

    private fun fromBitrate(kbps: Int, high: Int = HIGH_KBPS): QualityTier = when {
        kbps >= high -> QualityTier.HIGH
        kbps >= NORMAL_KBPS -> QualityTier.NORMAL
        else -> QualityTier.NONE
    }

    /** Reads a source's quality text, for example "FLAC 16-bit", "Hi-Res" or "320 kbps". */
    internal fun fromText(text: String?): QualityTier {
        val t = text?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (t.isEmpty()) return QualityTier.NONE
        return when {
            "atmos" in t -> QualityTier.ATMOS
            "hi-res" in t || "hires" in t || "24-bit" in t || "24 bit" in t || "24bit" in t -> QualityTier.HI_RES
            "lossless" in t || "flac" in t || "alac" in t || "wav" in t -> QualityTier.LOSSLESS
            "very high" in t || "320" in t -> QualityTier.HIGH
            else -> KBPS.find(t)?.groupValues?.get(1)?.toIntOrNull()
                ?.let(::fromBitrate) ?: QualityTier.NONE
        }
    }

    private val KBPS = Regex("(\\d{2,4})\\s*kbps")
}
