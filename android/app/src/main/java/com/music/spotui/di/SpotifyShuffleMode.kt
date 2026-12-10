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

package com.music.spotui.di

import java.util.Locale

/**
 * Shuffle state reported by the Spotify web player, keyed by its wire value.
 *
 * [isEnabled] is true for [SHUFFLE] and [SMART_SHUFFLE]. Any value the player does not
 * recognise maps to [UNKNOWN].
 */
enum class SpotifyShuffleMode(
    /** The string the Spotify player uses for this mode. */
    val wireValue: String,
) {
    UNKNOWN("unknown"),
    OFF("off"),
    SHUFFLE("shuffle"),
    SMART_SHUFFLE("smart_shuffle");

    /** True when shuffle is active, either plain or smart. */
    fun isEnabled(): Boolean = this == SHUFFLE || this == SMART_SHUFFLE

    companion object {
        /**
         * Maps a player value to a mode. The input is trimmed and compared case-insensitively.
         * `smart-shuffle` and `smart shuffle` are accepted as aliases for [SMART_SHUFFLE].
         * A null or unrecognised value returns [UNKNOWN].
         */
        fun fromWireValue(value: String?): SpotifyShuffleMode {
            val normalized = (value ?: "").trim().lowercase(Locale.ROOT)
            return when (normalized) {
                OFF.wireValue -> OFF
                SHUFFLE.wireValue -> SHUFFLE
                SMART_SHUFFLE.wireValue, "smart-shuffle", "smart shuffle" -> SMART_SHUFFLE
                else -> UNKNOWN
            }
        }
    }
}
