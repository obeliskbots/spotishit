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

package com.music.spotui.data.entity

import kotlinx.serialization.Serializable

/** A track in the queue, a library list or a search result. */
@Serializable
data class SongsModel @JvmOverloads constructor(
    val id: Int,
    val title: String,
    val album: String,
    val singer: String,
    val coverUri: String,
    val url: String,
    // Real Spotify track id (e.g. "3n3Ppam7vgaVa1iaRUc9Lp"), kept so playback can seed
    // Spotify's recommendations endpoint for autoplay radio. Empty when unknown.
    val spotifyTrackId: String = "",
    // Whether the Spotify track is the explicit version, so content providers can pick the
    // matching explicit or clean edit.
    val explicit: Boolean = false,
    // Track length in ms (from Spotify). Used to disambiguate provider matches: a
    // same-title, different-artist song almost always has a different duration.
    val durationMs: Int = 0,
    // When the track was added to its playlist, in epoch milliseconds. Filled only for
    // playlist tracks whose response carries the date; null for every other source, and
    // for playlist tracks cached before the date was stored.
    val addedAt: Long? = null,
    // Spotify's playability answer for the track: true or false when the response states it,
    // null when it does not. A false value marks the row as unavailable for navigation.
    val spotifyPlayable: Boolean? = null,
) {
    constructor() : this(-1, "", "", "", "", "", "")
}

/**
 * These songs, each as the object [known] holds when it has an equal one, or [known] itself when
 * nothing changed. A list that was read again then takes up memory only for the songs that are new.
 */
fun List<SongsModel>.sharedWith(known: List<SongsModel>?): List<SongsModel> {
    if (known == null) return this
    if (this == known) return known
    val held = known.associateBy { it }
    return map { held[it] ?: it }
}
