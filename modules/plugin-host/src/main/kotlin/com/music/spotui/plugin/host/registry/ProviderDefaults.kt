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

    /** Package identifier blocked for previously installed copies. */
    const val RETIRED_OCTAVE_ID: String = "com.music.spotui.plugin.octave"

    /** Package identifier of the YouTube plugin. */
    const val YOUTUBE_ID: String = "com.music.spotui.plugin.youtube"
    const val NOTEBURNER_ID: String = "com.music.spotui.plugin.noteburner"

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
        TierClass.LOSSLESS -> listOf(MONOCHROME_ID, NOTEBURNER_ID, DIRECT_ID, YOUTUBE_ID)
        TierClass.STANDARD -> listOf(DIRECT_ID, NOTEBURNER_ID, YOUTUBE_ID)
    }

    private fun downloadSeed(qualityTier: String?): List<String> = when (tierClass(qualityTier)) {
        TierClass.LOSSLESS -> listOf(MONOCHROME_ID, DIRECT_ID, NOTEBURNER_ID, YOUTUBE_ID)
        TierClass.STANDARD -> listOf(DIRECT_ID, NOTEBURNER_ID, MONOCHROME_ID, YOUTUBE_ID)
    }

    private enum class TierClass { STANDARD, LOSSLESS }

    private fun tierClass(qualityTier: String?): TierClass = when (qualityTier) {
        PluginContract.Quality.ATMOS, PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIRES -> TierClass.LOSSLESS
        else -> TierClass.STANDARD
    }
}
