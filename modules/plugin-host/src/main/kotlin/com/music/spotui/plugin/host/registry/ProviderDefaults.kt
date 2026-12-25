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
package com.music.spotui.plugin.host.registry

import com.music.spotui.plugin.api.PluginContract

/**
 * Seed orders used when the user has not saved an order for a capability and quality tier.
 *
 * A seed lists provider IDs in the order they are tried. Providers that are not installed, not
 * enabled, or not approved are skipped, and installed providers that a seed does not name follow
 * the seeded entries by default priority and ID. The seeds keep the built-in Direct provider
 * first for the standard tiers, so a device without plugins behaves as it did before plugin
 * dispatch existed.
 */
object ProviderDefaults {
    /** Stable identifier of the built-in Direct provider. */
    const val DIRECT_ID: String = "direct"

    /** Package identifier of the Monochrome plugin. */
    const val MONOCHROME_ID: String = "com.music.spotui.plugin.monochrome"

    /** Package identifier of the YouTube plugin. */
    const val YOUTUBE_ID: String = "com.music.spotui.plugin.youtube"
    const val NOTEBURNER_ID: String = "com.music.spotui.plugin.noteburner"

    /** Package identifier of the JioSaavn plugin, placed after Direct and before YouTube at the standard tiers. */
    const val JIOSAAVN_ID: String = "com.music.spotui.plugin.jiosaavn"

    /** Package identifier of the SpotiFLAC plugin, which saves lossless FLAC downloads. */
    const val SPOTIFLAC_ID: String = "com.music.spotui.plugin.spotiflac"

    /** Package identifiers of the Qobuz, Tidal and Sidify plugins. */
    const val QOBUZ_ID: String = "com.music.spotui.plugin.qobuz"
    const val TIDAL_ID: String = "com.music.spotui.plugin.tidal"
    const val SIDIFY_ID: String = "com.music.spotui.plugin.sidify"

    /** Package identifier of the ARCOD plugin, which plays FLAC from ARCOD Player with the listener's account. */
    const val ARCOD_ID: String = "com.music.spotui.plugin.arcod"

    /** Package identifier of the Cyan plugin, which plays and saves lossless FLAC from Amazon Music. */
    const val CYAN_ID: String = "com.music.spotui.plugin.cyan"

    /** Package identifier of the Ak1ra plugin, which plays and saves lossless ALAC. */
    const val AK1RA_ID: String = "com.music.spotui.plugin.ak1ra"

    /** Package identifier of the NetEase Cloud Music plugin, which plays and saves FLAC or MP3 320 kbps. */
    const val NCM_ID: String = "com.music.spotui.plugin.ncm"

    /** Provider identifier of the Lossless FLAC Orpheon package from the extension catalog. */
    const val LOSSLESS_FLAC_ID: String = "orpheon.audio.lossless.flac"

    /**
     * The lossless sources first-start setup installs, in the order they lead the lossless tiers
     * for playback and downloads. Ak1ra is first, then Cyan, Lossless FLAC, ARCOD, Monochrome and
     * SpotiFLAC. Sources that are not installed are skipped.
     */
    val LOSSLESS_SEED: List<String> = listOf(
        AK1RA_ID,
        CYAN_ID,
        LOSSLESS_FLAC_ID,
        ARCOD_ID,
        MONOCHROME_ID,
        SPOTIFLAC_ID,
    )

    /**
     * Sources known to return lossless audio, used for extensions whose manifest does not declare
     * `lossless`. Orpheon packages are registered under `orpheon.<package id>`.
     */
    val KNOWN_LOSSLESS: Set<String> = setOf(
        SPOTIFLAC_ID,
        MONOCHROME_ID,
        QOBUZ_ID,
        TIDAL_ID,
        ARCOD_ID,
        CYAN_ID,
        AK1RA_ID,
        NCM_ID,
        LOSSLESS_FLAC_ID,
        "orpheon.community.spotiflacbridge",
        // Qobuz (Orpheon) answers with FLAC files only.
        "orpheon.io.github.you.qobuz",
    )

    /**
     * Whether [providerId] returns lossless audio. A manifest declaration ([declared]) wins; without
     * one the known list decides, so a source that only lists `lossless` among its supported
     * qualities is not taken for a lossless source.
     */
    fun returnsLossless(providerId: String, declared: Boolean? = null): Boolean =
        declared ?: (providerId in KNOWN_LOSSLESS)

    /** True for the tiers that ask for lossless audio. */
    fun isLosslessTier(qualityTier: String?): Boolean = tierClass(qualityTier) == TierClass.LOSSLESS

    /** Rejects standard playback tiers that Monochrome advertises for downloads only. */
    fun supportsPlaybackTier(providerId: String, qualityTier: String?): Boolean =
        providerId != MONOCHROME_ID ||
            (qualityTier != PluginContract.Quality.HIGH && qualityTier != PluginContract.Quality.DATA_SAVER)

    /**
     * Returns the seed order for [capability] at [qualityTier], or an empty list when the
     * capability has no seed. A `null` tier uses the standard-quality seed.
     */
    fun seedFor(capability: ProviderCapability, qualityTier: String?): List<String> = when (capability) {
        ProviderCapability.STREAM -> streamSeed(qualityTier)
        ProviderCapability.DOWNLOAD -> downloadSeed(qualityTier)
        else -> emptyList()
    }

    private fun streamSeed(qualityTier: String?): List<String> = when (tierClass(qualityTier)) {
        TierClass.LOSSLESS -> LOSSLESS_SEED + listOf(NOTEBURNER_ID, DIRECT_ID, YOUTUBE_ID)
        TierClass.STANDARD -> listOf(DIRECT_ID, NOTEBURNER_ID, JIOSAAVN_ID, YOUTUBE_ID)
    }

    private fun downloadSeed(qualityTier: String?): List<String> = when (tierClass(qualityTier)) {
        TierClass.LOSSLESS -> LOSSLESS_SEED + listOf(DIRECT_ID, NOTEBURNER_ID, YOUTUBE_ID)
        TierClass.STANDARD -> listOf(DIRECT_ID, NOTEBURNER_ID, MONOCHROME_ID, JIOSAAVN_ID, YOUTUBE_ID)
    }

    private enum class TierClass { STANDARD, LOSSLESS }

    private fun tierClass(qualityTier: String?): TierClass = when (qualityTier) {
        PluginContract.Quality.ATMOS, PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIRES -> TierClass.LOSSLESS
        else -> TierClass.STANDARD
    }
}
