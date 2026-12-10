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

import kotlin.math.abs

/**
 * Host-side checks that an extension's stream is the requested recording.
 *
 * Every extension does its own matching, but the host has the catalog facts for the track (its
 * length and whether the catalog can play it) and applies the same rules to all of them:
 *
 * - Catalog sources look a track up by its catalog ID. When the catalog reports the track as not
 *   playable, such a source can only return a substitute (another release or another recording),
 *   so the host does not ask it.
 * - Once a stream is prepared, its decoded length is compared with the catalog length. Catalog
 *   sources must match closely, because they return the catalog's own file. Search sources (which
 *   find the song by title and artist) get a wider margin for intros, outros and silence, which
 *   still separates a different song or a sped-up or slowed version from the original.
 */
object TrackIdentityCheck {
    /** Smallest length difference that counts for a catalog source, in ms. */
    const val CATALOG_MIN_MS = 3_000L

    /** Share of the catalog length that counts for a catalog source. */
    const val CATALOG_RATIO = 0.025

    /** Smallest length difference that counts for a search source, in ms. */
    const val SEARCH_MIN_MS = 20_000L

    /** Share of the catalog length that counts for a search source. */
    const val SEARCH_RATIO = 0.12

    /**
     * True when a stream of [actualMs] cannot be the track of [expectedMs]. Unknown lengths (zero,
     * negative, or under five seconds for the stream) never count as a mismatch.
     */
    fun lengthMismatch(expectedMs: Long, actualMs: Long, catalogSource: Boolean): Boolean {
        if (expectedMs <= 0L || actualMs < 5_000L) return false
        val ratio = if (catalogSource) CATALOG_RATIO else SEARCH_RATIO
        val floor = if (catalogSource) CATALOG_MIN_MS else SEARCH_MIN_MS
        val allowed = maxOf(floor, (expectedMs * ratio).toLong())
        return abs(actualMs - expectedMs) > allowed
    }

    /** True when the catalog stated that it cannot play the track. Unknown counts as playable. */
    fun catalogUnplayable(spotifyPlayable: Boolean?): Boolean = spotifyPlayable == false
}
