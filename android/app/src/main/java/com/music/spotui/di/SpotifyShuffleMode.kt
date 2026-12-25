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

import android.content.Context
import com.music.spotui.modes.AppModes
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

    /** The mode that follows this one where a single button steps through them. */
    fun next(context: Context): SpotifyShuffleMode {
        val modes = offered(context)
        // An unknown mode counts as off. A mode that is not offered any more is followed by off.
        val at = modes.indexOf(if (this == UNKNOWN) OFF else this)
        return modes[(at + 1) % modes.size]
    }

    companion object {
        /**
         * The modes the listener can choose. Smart Shuffle adds songs that Spotify recommends, so
         * it is left out where only the phone's own music is used.
         */
        @JvmStatic
        fun offered(context: Context): List<SpotifyShuffleMode> =
            if (AppModes.spotifyEnabled(context)) listOf(OFF, SHUFFLE, SMART_SHUFFLE) else listOf(OFF, SHUFFLE)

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
